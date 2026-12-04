import CommonCrypto
import CryptoKit
import Foundation

/// The Android PWENC v1 envelope. No plaintext or passphrase is written to disk.
enum AndroidBackupReader {
    private static let magic = Data("PWENC".utf8)
    private static let headerSize = 35
    private static let tagSize = 16
    private static let frameSize = 64 * 1024

    enum Failure: Error {
        case unsupported, damaged, authentication

        var message: String {
            switch self {
            case .unsupported:
                return "This encrypted backup version is unsupported. Nothing was imported."
            case .damaged:
                return "This encrypted backup is damaged or incomplete. Nothing was imported."
            case .authentication:
                return "The passphrase is incorrect or the backup was changed. Nothing was imported."
            }
        }
    }

    static func validateEnvelope(_ data: Data) throws {
        let envelope = try Header(data)
        var offset = envelope.bytes.endIndex
        while true {
            let frame = try Frame(data, offset: offset)
            offset = frame.end
            if frame.isLast {
                guard offset == data.endIndex else { throw Failure.damaged }
                return
            }
        }
    }

    static func decrypt(_ data: Data, passphrase: String) throws -> Data {
        let envelope = try Header(data)
        let key = try deriveKey(passphrase: passphrase, salt: envelope.salt, iterations: envelope.iterations)
        var plaintext = Data()
        var offset = envelope.bytes.endIndex
        var index: UInt32 = 0

        while true {
            let frame = try Frame(data, offset: offset)
            var indexBytes = index.bigEndian
            let encodedIndex = withUnsafeBytes(of: &indexBytes) { Data($0) }
            let nonce = try AES.GCM.Nonce(data: envelope.noncePrefix + encodedIndex)
            let aad = envelope.bytes + encodedIndex + Data([frame.flag])
            let sealed = try AES.GCM.SealedBox(
                nonce: nonce,
                ciphertext: data[frame.start ..< frame.end - tagSize],
                tag: data[frame.end - tagSize ..< frame.end]
            )
            do {
                plaintext.append(try AES.GCM.open(sealed, using: key, authenticating: aad))
            } catch {
                throw index == 0 ? Failure.authentication : Failure.damaged
            }
            offset = frame.end
            if frame.isLast {
                guard offset == data.endIndex else { throw Failure.damaged }
                return plaintext
            }
            guard index < UInt32.max else { throw Failure.damaged }
            index += 1
        }
    }

    private struct Header {
        let bytes: Data
        let iterations: UInt32
        let salt: Data
        let noncePrefix: Data

        init(_ data: Data) throws {
            guard data.starts(with: magic), data.count >= headerSize else { throw Failure.damaged }
            let start = data.startIndex
            guard data[start + 5] == 1, data[start + 6] == 1 else { throw Failure.unsupported }
            iterations = readUInt32(data, at: start + 7)
            guard (100_000 ... 2_000_000).contains(iterations) else { throw Failure.unsupported }
            bytes = data[start ..< start + headerSize]
            salt = data[start + 11 ..< start + 27]
            noncePrefix = data[start + 27 ..< start + headerSize]
        }
    }

    private struct Frame {
        let flag: UInt8
        let start: Int
        let end: Int
        var isLast: Bool { flag == 1 }

        init(_ data: Data, offset: Int) throws {
            guard data.endIndex - offset >= 5 else { throw Failure.damaged }
            flag = data[offset]
            let length = Int(readUInt32(data, at: offset + 1))
            start = offset + 5
            guard flag <= 1, (tagSize ... frameSize + tagSize).contains(length),
                  length <= data.endIndex - start else { throw Failure.damaged }
            end = start + length
        }
    }

    private static func readUInt32(_ data: Data, at start: Int) -> UInt32 {
        data[start ..< start + 4].reduce(0) { ($0 << 8) | UInt32($1) }
    }

    private static func deriveKey(passphrase: String, salt: Data, iterations: UInt32) throws -> SymmetricKey {
        // Android's PBEKeySpec is fed Unicode NFC. The provider uses UTF-8 for PBKDF2.
        var password = Data(passphrase.precomposedStringWithCanonicalMapping.utf8)
        var key = Data(count: 32)
        defer {
            password.resetBytes(in: 0 ..< password.count)
            key.resetBytes(in: 0 ..< key.count)
        }
        let keyCount = key.count
        let status = password.withUnsafeBytes { passwordBytes in
            salt.withUnsafeBytes { saltBytes in
                key.withUnsafeMutableBytes { keyBytes in
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2),
                        passwordBytes.bindMemory(to: CChar.self).baseAddress, passwordBytes.count,
                        saltBytes.bindMemory(to: UInt8.self).baseAddress, saltBytes.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), iterations,
                        keyBytes.bindMemory(to: UInt8.self).baseAddress, keyCount
                    )
                }
            }
        }
        guard status == kCCSuccess else { throw Failure.authentication }
        return SymmetricKey(data: key)
    }
}
