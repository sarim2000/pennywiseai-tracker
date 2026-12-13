package com.pennywiseai.tracker.domain.security

import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openpgp.PGPCompressedData
import org.bouncycastle.openpgp.PGPCompressedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPBEEncryptedData
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.jcajce.JcaKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPDigestCalculatorProviderBuilder
import org.bouncycastle.openpgp.operator.jcajce.JcePBEDataDecryptorFactoryBuilder
import org.bouncycastle.openpgp.operator.jcajce.JcePBEKeyEncryptionMethodGenerator
import org.bouncycastle.openpgp.operator.jcajce.JcePGPDataEncryptorBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.security.Security
import java.util.Date

object GpgEncryption {
    private val bcProvider: BouncyCastleProvider by lazy {
        val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        if (existing is BouncyCastleProvider) {
            existing
        } else {
            val provider = BouncyCastleProvider()
            try {
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            } catch (_: Exception) {}
            Security.addProvider(provider)
            provider
        }
    }
    private val secureRandom = SecureRandom()

    /**
     * Encrypts [data] symmetrically using OpenPGP AES-256 standard format.
     * Compatible with standard `gpg --decrypt <filename>` on Linux/macOS/Windows.
     */
    fun encryptSymmetric(
        data: ByteArray,
        passphrase: CharArray,
        fileName: String = "backup.bean",
        armor: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val targetStream: OutputStream = if (armor) ArmoredOutputStream(out) else out

        val encGen = PGPEncryptedDataGenerator(
            JcePGPDataEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256)
                .setWithIntegrityPacket(true)
                .setProvider(bcProvider)
                .setSecureRandom(secureRandom)
        )
        encGen.addMethod(
            JcePBEKeyEncryptionMethodGenerator(passphrase)
                .setProvider(bcProvider)
                .setSecureRandom(secureRandom)
        )

        val encOut = encGen.open(targetStream, ByteArray(1 shl 16))
        val comData = PGPCompressedDataGenerator(CompressionAlgorithmTags.ZIP)
        val comOut = comData.open(encOut)

        val lData = PGPLiteralDataGenerator()
        val pOut = lData.open(
            comOut,
            PGPLiteralData.BINARY,
            fileName,
            data.size.toLong(),
            Date()
        )
        pOut.write(data)
        pOut.close()
        lData.close()

        comOut.close()
        comData.close()

        encOut.close()
        encGen.close()

        if (armor) targetStream.close()
        return out.toByteArray()
    }

    /**
     * Decrypts symmetrically encrypted OpenPGP [encryptedData] using [passphrase].
     * Throws [PGPException] or [IllegalArgumentException] if the passphrase is incorrect or data corrupted.
     */
    fun decryptSymmetric(
        encryptedData: ByteArray,
        passphrase: CharArray
    ): ByteArray {
        val inStream: InputStream = PGPUtil.getDecoderStream(ByteArrayInputStream(encryptedData))
        val pgpFactory = PGPObjectFactory(inStream, JcaKeyFingerprintCalculator())

        var obj = pgpFactory.nextObject()
        // Encrypted data list might be preceded by marker packet
        if (obj !is PGPEncryptedDataList) {
            obj = pgpFactory.nextObject()
        }

        val encList = obj as? PGPEncryptedDataList
            ?: throw IllegalArgumentException("No encrypted data found in stream")

        val pbe = encList.filterIsInstance<PGPPBEEncryptedData>().firstOrNull()
            ?: throw IllegalArgumentException("No passphrase-encrypted (PBE) data found")

        val decryptorFactory = JcePBEDataDecryptorFactoryBuilder(
            JcaPGPDigestCalculatorProviderBuilder().setProvider(bcProvider).build()
        ).setProvider(bcProvider).build(passphrase)

        val clearStream = try {
            pbe.getDataStream(decryptorFactory)
        } catch (e: Exception) {
            throw PGPException("Failed to decrypt: incorrect passphrase or corrupted data", e)
        }

        val plainFactory = PGPObjectFactory(clearStream, JcaKeyFingerprintCalculator())
        var message = plainFactory.nextObject()

        if (message is PGPCompressedData) {
            val compFactory = PGPObjectFactory(message.dataStream, JcaKeyFingerprintCalculator())
            message = compFactory.nextObject()
        }

        val litData = message as? PGPLiteralData
            ?: throw IllegalArgumentException("Unexpected decrypted packet type: ${message?.javaClass?.simpleName}")

        val out = ByteArrayOutputStream()
        litData.inputStream.copyTo(out)

        if (pbe.isIntegrityProtected && !pbe.verify()) {
            throw PGPException("Message integrity check failed (data was modified or wrong passphrase)")
        }

        return out.toByteArray()
    }

    /**
     * Checks if the given bytes represent OpenPGP encrypted content (binary or ASCII armored).
     */
    fun isPgpEncrypted(data: ByteArray): Boolean {
        if (data.size < 5) return false
        val textHeader = String(data.take(30).toByteArray(), Charsets.US_ASCII)
        if (textHeader.startsWith("-----BEGIN PGP")) return true

        // Binary OpenPGP packet tag check: tag 9 (0x80 | 0x20 | 0x04) or new packet format
        val firstByte = data[0].toInt() and 0xFF
        val isOldHeader = (firstByte and 0x80) != 0
        return isOldHeader
    }
}
