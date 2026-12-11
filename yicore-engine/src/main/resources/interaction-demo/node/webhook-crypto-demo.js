import {
  constants,
  createCipheriv,
  createPrivateKey,
  createSign,
  publicEncrypt,
  randomBytes
} from 'node:crypto'
import { readFileSync } from 'node:fs'
import { sm2, sm4 } from 'sm-crypto'

const CONSUMER_CODE = '__CONSUMER_CODE__'
const CRYPTO_SUITE = '__CRYPTO_SUITE__'
const YICORE_PUBLIC_KEY_DER = Buffer.from('__YICORE_PUBLIC_KEY_BASE64__', 'base64')

function decodePem(value) {
  return Buffer.from(value.replace(/-----BEGIN [^-]+-----|-----END [^-]+-----|\s/g, ''), 'base64')
}

function canonical(envelope) {
  return Buffer.from([
    CONSUMER_CODE,
    envelope.version,
    String(envelope.timestamp),
    envelope.nonce,
    envelope.encryptedKey,
    envelope.iv,
    envelope.bizData
  ].join('\n'), 'utf8')
}

function extractSm2Public(der) {
  const marker = Buffer.from([0x03, 0x42, 0x00, 0x04])
  const offset = der.lastIndexOf(marker)
  if (offset < 0) throw new Error('无法从 X.509 DER 读取 SM2 公钥')
  return der.subarray(offset + marker.length, offset + marker.length + 64).toString('hex')
}

function extractSm2Private(der) {
  const marker = Buffer.from([0x04, 0x20])
  const offset = der.lastIndexOf(marker)
  if (offset < 0) throw new Error('无法从 PKCS#8 DER 读取 SM2 私钥')
  return der.subarray(offset + marker.length, offset + marker.length + 32).toString('hex')
}

function encryptWebhook(business, privatePem) {
  const privateDer = decodePem(privatePem)
  const key = randomBytes(CRYPTO_SUITE === 'RSA_AES' ? 32 : 16)
  const iv = randomBytes(CRYPTO_SUITE === 'RSA_AES' ? 12 : 16)
  const plaintext = Buffer.from(JSON.stringify(business), 'utf8')
  let ciphertext
  let encryptedKey

  if (CRYPTO_SUITE === 'RSA_AES') {
    const cipher = createCipheriv('aes-256-gcm', key, iv)
    ciphertext = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()])
    encryptedKey = publicEncrypt({
      key: { key: YICORE_PUBLIC_KEY_DER, format: 'der', type: 'spki' },
      padding: constants.RSA_PKCS1_OAEP_PADDING,
      oaepHash: 'sha256'
    }, key)
  } else {
    ciphertext = Buffer.from(sm4.encrypt([...plaintext], [...key], {
      mode: 'cbc', iv: [...iv], output: 'array'
    }))
    let encryptedHex = sm2.doEncrypt([...key], extractSm2Public(YICORE_PUBLIC_KEY_DER), 1)
    if (!encryptedHex.startsWith('04')) encryptedHex = `04${encryptedHex}`
    encryptedKey = Buffer.from(encryptedHex, 'hex')
  }

  const envelope = {
    version: '1.0',
    timestamp: Date.now(),
    nonce: randomBytes(16).toString('base64url'),
    encryptedKey: encryptedKey.toString('base64'),
    iv: iv.toString('base64'),
    bizData: ciphertext.toString('base64')
  }
  const data = canonical(envelope)
  if (CRYPTO_SUITE === 'RSA_AES') {
    const signer = createSign('RSA-SHA256')
    signer.update(data)
    signer.end()
    envelope.sign = signer.sign(createPrivateKey(privatePem)).toString('base64')
  } else {
    const signatureHex = sm2.doSignature([...data], extractSm2Private(privateDer), {
      hash: true,
      der: true,
      userId: '1234567812345678'
    })
    envelope.sign = Buffer.from(signatureHex, 'hex').toString('base64')
  }
  return envelope
}

const privatePath = process.argv[2] || 'consumer-private-key.pem'
const business = process.argv[3]
  ? JSON.parse(readFileSync(process.argv[3], 'utf8'))
  : {
      chainName: 'replace-with-chain-name',
      params: { orderId: 'demo-order-001' },
      async: false,
      idempotencyKey: `demo-${Date.now()}`
    }
const envelope = encryptWebhook(business, readFileSync(privatePath, 'utf8'))
console.log(`X-YiCore-Consumer-Code: ${CONSUMER_CODE}`)
console.log('Content-Type: application/json\n')
console.log(JSON.stringify(envelope, null, 2))
