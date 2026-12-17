import CommonCrypto
import CryptoKit
import Foundation
import Security

/// The PennyWise PWENC v1 envelope, shared by iOS and Android.
enum AndroidBackupReader {
    private static let magic = Data("PWENC".utf8)
    private static let headerSize = 35
    private static let tagSize = 16
    private static let frameSize = 64 * 1024
    static let minimumNewPassphraseLength = 8

    enum Failure: Error {
        case unsupported, damaged, authentication

        var message: String {
            switch self {
            case .unsupported:
                return String(localized: "This encrypted backup version is unsupported. Nothing was imported.")
            case .damaged:
                return String(localized: "This encrypted backup is damaged or incomplete. Nothing was imported.")
            case .authentication:
                return String(localized: "The passphrase is incorrect or the backup was changed. Nothing was imported.")
            }
        }
    }

    static func encrypt(_ plaintext: Data, passphrase: String) throws -> Data {
        let iterations: UInt32 = 310_000
        guard passphrase.utf16.count >= minimumNewPassphraseLength else { throw Failure.authentication }
        let salt = try randomBytes(count: 16)
        let noncePrefix = try randomBytes(count: 8)
        let header = magic + Data([1, 1]) + encoded(iterations) + salt + noncePrefix
        let key = try deriveKey(passphrase: passphrase, salt: salt, iterations: iterations)
        var output = header
        var offset = plaintext.startIndex
        var index: UInt32 = 0
        repeat {
            let end = offset + min(frameSize, plaintext.endIndex - offset)
            let flag: UInt8 = end == plaintext.endIndex ? 1 : 0
            let indexBytes = encoded(index)
            let nonce = try AES.GCM.Nonce(data: noncePrefix + indexBytes)
            let box = try AES.GCM.seal(plaintext[offset..<end], using: key, nonce: nonce,
                                       authenticating: header + indexBytes + Data([flag]))
            output.append(flag)
            output.append(encoded(UInt32(box.ciphertext.count + box.tag.count)))
            output.append(box.ciphertext)
            output.append(box.tag)
            if flag == 1 { return output }
            guard index < UInt32.max else { throw Failure.damaged }
            index += 1
            offset = end
        } while true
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
            let encodedIndex = encoded(index)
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

    private static func encoded(_ number: UInt32) -> Data {
        var bigEndian = number.bigEndian
        return withUnsafeBytes(of: &bigEndian) { Data($0) }
    }

    private static func randomBytes(count: Int) throws -> Data {
        var bytes = Data(count: count)
        let status = bytes.withUnsafeMutableBytes { buffer in
            SecRandomCopyBytes(kSecRandomDefault, buffer.count, buffer.baseAddress!)
        }
        guard status == errSecSuccess else { throw CocoaError(.fileWriteUnknown) }
        return bytes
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
