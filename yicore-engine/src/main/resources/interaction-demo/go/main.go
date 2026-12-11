package main

import (
	"bytes"
	"crypto"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"os"
	"strings"
	"time"

	"github.com/tjfoc/gmsm/sm2"
	"github.com/tjfoc/gmsm/sm4"
	gmX509 "github.com/tjfoc/gmsm/x509"
)

const consumerCode = "__CONSUMER_CODE__"
const cryptoSuite = "__CRYPTO_SUITE__"
const yiCorePublicKeyBase64 = "__YICORE_PUBLIC_KEY_BASE64__"

type Envelope struct {
	Version      string `json:"version"`
	Timestamp    int64  `json:"timestamp"`
	Nonce        string `json:"nonce"`
	EncryptedKey string `json:"encryptedKey"`
	IV           string `json:"iv"`
	BizData      string `json:"bizData"`
	Sign         string `json:"sign"`
}

func main() {
	privatePath := "consumer-private-key.pem"
	if len(os.Args) > 1 {
		privatePath = os.Args[1]
	}
	business := map[string]any{
		"chainName": "replace-with-chain-name",
		"params": map[string]any{"orderId": "demo-order-001"},
		"async": false,
		"idempotencyKey": fmt.Sprintf("demo-%d", time.Now().UnixMilli()),
	}
	if len(os.Args) > 2 {
		must(json.Unmarshal(mustRead(os.Args[2]), &business))
	}
	envelope := encryptWebhook(mustRead(privatePath), mustJSON(business))
	fmt.Printf("X-YiCore-Consumer-Code: %s\n", consumerCode)
	fmt.Println("Content-Type: application/json")
	fmt.Println()
	formatted, err := json.MarshalIndent(envelope, "", "  ")
	must(err)
	fmt.Println(string(formatted))
}

func encryptWebhook(privatePEM, plaintext []byte) Envelope {
	publicDER, err := base64.StdEncoding.DecodeString(yiCorePublicKeyBase64)
	must(err)
	keySize, ivSize := 32, 12
	if cryptoSuite == "SM2_SM4" {
		keySize, ivSize = 16, 16
	}
	key, iv, nonce := random(keySize), random(ivSize), random(16)
	var encryptedKey, ciphertext, signature []byte

	if cryptoSuite == "RSA_AES" {
		publicAny, err := x509.ParsePKIXPublicKey(publicDER)
		must(err)
		publicKey := publicAny.(*rsa.PublicKey)
		encryptedKey, err = rsa.EncryptOAEP(sha256.New(), rand.Reader, publicKey, key, nil)
		must(err)
		ciphertext = encryptGCM(key, iv, plaintext)
	} else {
		publicKey, err := gmX509.ParseSm2PublicKey(publicDER)
		must(err)
		encryptedKey, err = sm2.Encrypt(publicKey, key, rand.Reader, sm2.C1C3C2)
		must(err)
		if len(encryptedKey) == 0 || encryptedKey[0] != 0x04 {
			encryptedKey = append([]byte{0x04}, encryptedKey...)
		}
		ciphertext = encryptSM4CBC(key, iv, plaintext)
	}

	envelope := Envelope{
		Version: "1.0", Timestamp: time.Now().UnixMilli(),
		Nonce: base64.RawURLEncoding.EncodeToString(nonce),
		EncryptedKey: base64.StdEncoding.EncodeToString(encryptedKey),
		IV: base64.StdEncoding.EncodeToString(iv),
		BizData: base64.StdEncoding.EncodeToString(ciphertext),
	}
	data := canonical(envelope)
	block, _ := pem.Decode(privatePEM)
	if block == nil {
		panic("invalid private key PEM")
	}
	if cryptoSuite == "RSA_AES" {
		privateAny, err := x509.ParsePKCS8PrivateKey(block.Bytes)
		must(err)
		digest := sha256.Sum256(data)
		signature, err = rsa.SignPKCS1v15(rand.Reader, privateAny.(*rsa.PrivateKey), crypto.SHA256, digest[:])
		must(err)
	} else {
		privateKey, err := gmX509.ParsePKCS8UnecryptedPrivateKey(block.Bytes)
		must(err)
		signature, err = privateKey.Sign(rand.Reader, data, nil)
		must(err)
	}
	envelope.Sign = base64.StdEncoding.EncodeToString(signature)
	return envelope
}

func canonical(value Envelope) []byte {
	return []byte(strings.Join([]string{consumerCode, value.Version,
		fmt.Sprint(value.Timestamp), value.Nonce, value.EncryptedKey, value.IV, value.BizData}, "\n"))
}

func encryptGCM(key, iv, plaintext []byte) []byte {
	block, err := aes.NewCipher(key)
	must(err)
	gcm, err := cipher.NewGCM(block)
	must(err)
	return gcm.Seal(nil, iv, plaintext, nil)
}

func encryptSM4CBC(key, iv, plaintext []byte) []byte {
	block, err := sm4.NewCipher(key)
	must(err)
	padding := block.BlockSize() - len(plaintext)%block.BlockSize()
	plaintext = append(plaintext, bytes.Repeat([]byte{byte(padding)}, padding)...)
	output := make([]byte, len(plaintext))
	cipher.NewCBCEncrypter(block, iv).CryptBlocks(output, plaintext)
	return output
}

func random(size int) []byte {
	value := make([]byte, size)
	_, err := rand.Read(value)
	must(err)
	return value
}

func mustRead(path string) []byte {
	value, err := os.ReadFile(path)
	must(err)
	return value
}

func mustJSON(value any) []byte {
	encoded, err := json.Marshal(value)
	must(err)
	return encoded
}

func must(err error) {
	if err != nil {
		panic(err)
	}
}
