import base64
import json
import os
import re
import sys
import time
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from gmssl import func, sm2, sm4

CONSUMER_CODE = "__CONSUMER_CODE__"
CRYPTO_SUITE = "__CRYPTO_SUITE__"
YICORE_PUBLIC_KEY_DER = base64.b64decode("__YICORE_PUBLIC_KEY_BASE64__")


def decode_pem(value: str) -> bytes:
    body = re.sub(r"-----BEGIN [^-]+-----|-----END [^-]+-----|\s", "", value)
    return base64.b64decode(body)


def canonical(envelope: dict) -> bytes:
    fields = [CONSUMER_CODE, envelope["version"], str(envelope["timestamp"]),
              envelope["nonce"], envelope["encryptedKey"], envelope["iv"],
              envelope["bizData"]]
    return "\n".join(fields).encode("utf-8")


def der_sm2_public(der: bytes) -> str:
    marker = b"\x03\x42\x00\x04"
    offset = der.rfind(marker)
    if offset < 0:
        raise ValueError("无法从 X.509 DER 读取 SM2 公钥")
    return der[offset + len(marker):offset + len(marker) + 64].hex()


def der_sm2_private(der: bytes) -> str:
    marker = b"\x04\x20"
    offset = der.rfind(marker)
    if offset < 0:
        raise ValueError("无法从 PKCS#8 DER 读取 SM2 私钥")
    return der[offset + len(marker):offset + len(marker) + 32].hex()


def encrypt_webhook(business: dict, private_pem: str) -> dict:
    private_der = decode_pem(private_pem)
    timestamp = int(time.time() * 1000)
    nonce = base64.urlsafe_b64encode(os.urandom(16)).rstrip(b"=").decode()
    plaintext = json.dumps(business, separators=(",", ":"), ensure_ascii=False).encode()

    if CRYPTO_SUITE == "RSA_AES":
        key, iv = AESGCM.generate_key(bit_length=256), os.urandom(12)
        ciphertext = AESGCM(key).encrypt(iv, plaintext, None)
        public_key = serialization.load_der_public_key(YICORE_PUBLIC_KEY_DER)
        encrypted_key = public_key.encrypt(
            key,
            padding.OAEP(mgf=padding.MGF1(hashes.SHA256()),
                         algorithm=hashes.SHA256(), label=None))
    else:
        key, iv = os.urandom(16), os.urandom(16)
        sm4_cipher = sm4.CryptSM4(padding_mode=sm4.PKCS7, mode=sm4.SM4_ENCRYPT)
        sm4_cipher.set_key(key, sm4.SM4_ENCRYPT)
        ciphertext = sm4_cipher.crypt_cbc(iv, plaintext)
        sm2_cipher = sm2.CryptSM2(public_key=der_sm2_public(YICORE_PUBLIC_KEY_DER),
                                  private_key=der_sm2_private(private_der),
                                  mode=1, asn1=True)
        encrypted_key = sm2_cipher.encrypt(key)
        if not encrypted_key.startswith(b"\x04"):
            encrypted_key = b"\x04" + encrypted_key

    envelope = {
        "version": "1.0",
        "timestamp": timestamp,
        "nonce": nonce,
        "encryptedKey": base64.b64encode(encrypted_key).decode(),
        "iv": base64.b64encode(iv).decode(),
        "bizData": base64.b64encode(ciphertext).decode(),
    }
    data = canonical(envelope)
    if CRYPTO_SUITE == "RSA_AES":
        private_key = serialization.load_der_private_key(private_der, password=None)
        signature = private_key.sign(data, padding.PKCS1v15(), hashes.SHA256())
    else:
        signature = bytes.fromhex(sm2_cipher.sign_with_sm3(data, func.random_hex(64)))
    envelope["sign"] = base64.b64encode(signature).decode()
    return envelope


def main() -> None:
    private_path = Path(sys.argv[1] if len(sys.argv) > 1 else "consumer-private-key.pem")
    business = ({"chainName": "replace-with-chain-name", "params": {"orderId": "demo-order-001"},
                 "async": False, "idempotencyKey": f"demo-{int(time.time() * 1000)}"}
                if len(sys.argv) < 3 else json.loads(Path(sys.argv[2]).read_text("utf-8")))
    envelope = encrypt_webhook(business, private_path.read_text("utf-8"))
    print(f"X-YiCore-Consumer-Code: {CONSUMER_CODE}")
    print("Content-Type: application/json\n")
    print(json.dumps(envelope, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
