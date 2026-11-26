package com.example.call_log_manager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java streaming AES-256-GCM container format for Full Backup v2 ({@code .nvpttt}).
 *
 * <p>Container layout:
 * <ul>
 *   <li>Header (45 bytes):
 *     {@code magic(8="NVPTTB02") || version(1=2) || iterations(4 BE) || salt(16) || baseNonce(12) || chunkSize(4 BE)}
 *   </li>
 *   <li>Frames (1..N):
 *     {@code frameLen(4 BE) || AES-256-GCM(ciphertext || 16-byte tag)}
 *   </li>
 * </ul>
 *
 * <p>Security properties:
 * <ul>
 *   <li>Key derivation: PBKDF2-HMAC-SHA256 (256-bit key, default 120,000 iterations).</li>
 *   <li>Per-chunk nonce: {@code baseNonce XOR (0..0 || bigEndian(chunkIndex))}.</li>
 *   <li>Per-chunk AAD (50 bytes): {@code headerBytes(45) || bigEndian(chunkIndex)(4) || isFinalByte(1)}.</li>
 *   <li>Always ends with an authenticated {@code isFinal = 1} chunk and rejects truncation,
 *       reordering, header tampering, ciphertext tampering, and trailing bytes.</li>
 * </ul>
 */
final class BackupCrypto {
    static final byte[] MAGIC = new byte[] {'N', 'V', 'P', 'T', 'T', 'B', '0', '2'};
    static final byte[] ZIP_MAGIC = new byte[] {0x50, 0x4B, 0x03, 0x04};
    static final int VERSION = 2;
    static final int HEADER_SIZE = 45;
    static final int SALT_BYTES = 16;
    static final int NONCE_BYTES = 12;
    static final int KEY_BITS = 256;
    static final int KEY_BYTES = 32;
    static final int GCM_TAG_BITS = 128;
    static final int GCM_TAG_BYTES = 16;
    static final int AAD_SIZE = HEADER_SIZE + 4 + 1;

    static final int DEFAULT_ITERATIONS = 120_000;
    static final int MIN_ITERATIONS = 10_000;
    static final int MAX_ITERATIONS = 2_000_000;

    static final int DEFAULT_CHUNK_SIZE = 65_536;
    static final int MIN_CHUNK_SIZE = 4_096;
    static final int MAX_CHUNK_SIZE = 4 * 1024 * 1024;

    static final long DEFAULT_MAX_PLAINTEXT_BYTES = 550L * 1024L * 1024L;

    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final String HMAC_SHA256_ALGORITHM = "HmacSHA256";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private BackupCrypto() {}

    static final class WrongPasswordOrCorruptException extends Exception {
        WrongPasswordOrCorruptException(String message) {
            super(message);
        }

        WrongPasswordOrCorruptException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static final class PlaintextLimitExceededException extends IOException {
        PlaintextLimitExceededException(String message) {
            super(message);
        }
    }

    static boolean isEncryptedMagic(byte[] prefix) {
        if (prefix == null || prefix.length < MAGIC.length) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (prefix[i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    static boolean isZipMagic(byte[] prefix) {
        if (prefix == null || prefix.length < ZIP_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < ZIP_MAGIC.length; i++) {
            if (prefix[i] != ZIP_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    static void wipe(char[] data) {
        if (data != null) {
            Arrays.fill(data, '\0');
        }
    }

    static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }

    static long encryptStream(InputStream input, OutputStream output, char[] password)
        throws IOException, GeneralSecurityException {
        return encryptStream(input, output, password, DEFAULT_ITERATIONS, DEFAULT_CHUNK_SIZE);
    }

    static long encryptStream(
        InputStream input,
        OutputStream output,
        char[] password,
        int iterations,
        int chunkSize
    ) throws IOException, GeneralSecurityException {
        if (input == null || output == null) {
            throw new IllegalArgumentException("Luồng đọc/ghi không được để trống.");
        }
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("Mật khẩu mã hóa không được để trống.");
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("Số vòng PBKDF2 không hợp lệ.");
        }
        if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
            throw new IllegalArgumentException("Kích thước khối mã hóa không hợp lệ.");
        }

        byte[] salt = new byte[SALT_BYTES];
        byte[] baseNonce = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        SECURE_RANDOM.nextBytes(baseNonce);

        byte[] header = new byte[HEADER_SIZE];
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
        header[8] = (byte) VERSION;
        writeIntBE(header, 9, iterations);
        System.arraycopy(salt, 0, header, 13, SALT_BYTES);
        System.arraycopy(baseNonce, 0, header, 29, NONCE_BYTES);
        writeIntBE(header, 41, chunkSize);

        byte[] keyBytes = null;
        byte[] plainBuf = new byte[chunkSize];
        byte[] cipherOutBuf = new byte[chunkSize + GCM_TAG_BYTES + 16];
        byte[] chunkNonce = new byte[NONCE_BYTES];
        byte[] aad = new byte[AAD_SIZE];
        byte[] frameLenBuf = new byte[4];

        try {
            keyBytes = deriveKey(password, salt, iterations);
            SecretKeySpec keySpec = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);

            output.write(header);

            long totalPlaintext = 0L;
            int lookahead = input.read();
            if (lookahead == -1) {
                encryptAndWriteChunk(
                    cipher,
                    keySpec,
                    header,
                    baseNonce,
                    chunkNonce,
                    aad,
                    frameLenBuf,
                    plainBuf,
                    0,
                    cipherOutBuf,
                    0,
                    true,
                    output
                );
            } else {
                int chunkIndex = 0;
                while (lookahead != -1) {
                    plainBuf[0] = (byte) lookahead;
                    int readLen = 1 + readUpTo(input, plainBuf, 1, chunkSize - 1);
                    if (readLen == chunkSize) {
                        lookahead = input.read();
                    } else {
                        lookahead = -1;
                    }
                    boolean isFinal = (lookahead == -1);
                    encryptAndWriteChunk(
                        cipher,
                        keySpec,
                        header,
                        baseNonce,
                        chunkNonce,
                        aad,
                        frameLenBuf,
                        plainBuf,
                        readLen,
                        cipherOutBuf,
                        chunkIndex,
                        isFinal,
                        output
                    );
                    totalPlaintext += readLen;
                    if (!isFinal) {
                        if (chunkIndex == Integer.MAX_VALUE) {
                            throw new IllegalStateException("Vượt quá số khối mã hóa tối đa.");
                        }
                        chunkIndex++;
                    }
                }
            }
            output.flush();
            return totalPlaintext;
        } finally {
            wipe(keyBytes);
            wipe(salt);
            wipe(baseNonce);
            wipe(header);
            wipe(plainBuf);
            wipe(cipherOutBuf);
            wipe(chunkNonce);
            wipe(aad);
        }
    }

    static long decryptStream(InputStream input, OutputStream output, char[] password)
        throws IOException, GeneralSecurityException, WrongPasswordOrCorruptException {
        return decryptStream(input, output, password, DEFAULT_MAX_PLAINTEXT_BYTES);
    }

    static long decryptStream(
        InputStream input,
        OutputStream output,
        char[] password,
        long maxPlaintextBytes
    ) throws IOException, GeneralSecurityException, WrongPasswordOrCorruptException {
        if (input == null || output == null) {
            throw new IllegalArgumentException("Luồng đọc/ghi không được để trống.");
        }
        if (password == null || password.length == 0) {
            throw new WrongPasswordOrCorruptException("Mật khẩu không được để trống.");
        }

        byte[] header = new byte[HEADER_SIZE];
        byte[] salt = new byte[SALT_BYTES];
        byte[] baseNonce = new byte[NONCE_BYTES];
        byte[] keyBytes = null;
        byte[] cipherBuf = null;
        byte[] plainOutBuf = null;
        byte[] chunkNonce = new byte[NONCE_BYTES];
        byte[] aad = new byte[AAD_SIZE];

        try {
            int headerRead = readUpTo(input, header, 0, HEADER_SIZE);
            if (headerRead != HEADER_SIZE) {
                throw new WrongPasswordOrCorruptException("Tệp sao lưu bị hỏng hoặc không đủ tiêu đề.");
            }
            if (!isEncryptedMagic(header)) {
                throw new WrongPasswordOrCorruptException("Tệp không đúng định dạng sao lưu mã hóa.");
            }
            int version = header[8] & 0xFF;
            if (version != VERSION) {
                throw new WrongPasswordOrCorruptException("Phiên bản sao lưu mã hóa không được hỗ trợ.");
            }
            int iterations = readIntBE(header, 9);
            if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
                throw new WrongPasswordOrCorruptException("Thông số mã hóa trong tệp không hợp lệ.");
            }
            System.arraycopy(header, 13, salt, 0, SALT_BYTES);
            System.arraycopy(header, 29, baseNonce, 0, NONCE_BYTES);
            int chunkSize = readIntBE(header, 41);
            if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
                throw new WrongPasswordOrCorruptException("Kích thước khối trong tệp sao lưu không hợp lệ.");
            }

            keyBytes = deriveKey(password, salt, iterations);
            SecretKeySpec keySpec = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);

            byte[] lenBuf = new byte[4];
            int firstLenRead = readUpTo(input, lenBuf, 0, 4);
            if (firstLenRead != 4) {
                throw new WrongPasswordOrCorruptException("Tệp sao lưu bị cắt ngắn hoặc rỗng.");
            }

            cipherBuf = new byte[chunkSize + GCM_TAG_BYTES];
            plainOutBuf = new byte[chunkSize + GCM_TAG_BYTES];
            byte[] nextLenBuf = new byte[4];
            int chunkIndex = 0;
            long totalPlaintext = 0L;

            while (true) {
                int frameLen = readIntBE(lenBuf, 0);
                if (frameLen < GCM_TAG_BYTES || frameLen > chunkSize + GCM_TAG_BYTES) {
                    throw new WrongPasswordOrCorruptException("Khối dữ liệu mã hóa không hợp lệ.");
                }
                long expectedPlainLen = (long) frameLen - GCM_TAG_BYTES;
                if (maxPlaintextBytes >= 0 && totalPlaintext + expectedPlainLen > maxPlaintextBytes) {
                    throw new PlaintextLimitExceededException(
                        "Dữ liệu giải mã vượt quá giới hạn dung lượng cho phép."
                    );
                }

                int cipherRead = readUpTo(input, cipherBuf, 0, frameLen);
                if (cipherRead != frameLen) {
                    throw new WrongPasswordOrCorruptException("Tệp sao lưu bị cắt ngắn giữa chừng.");
                }

                int nextLenRead = readUpTo(input, nextLenBuf, 0, 4);
                if (nextLenRead != 0 && nextLenRead != 4) {
                    throw new WrongPasswordOrCorruptException("Tệp sao lưu chứa dữ liệu thừa ở cuối tệp.");
                }
                boolean isFinal = (nextLenRead == 0);

                deriveChunkNonce(baseNonce, chunkIndex, chunkNonce);
                buildAad(header, chunkIndex, isFinal, aad);
                GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, chunkNonce);
                cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec);
                cipher.updateAAD(aad);

                int plainLen;
                try {
                    plainLen = cipher.doFinal(cipherBuf, 0, frameLen, plainOutBuf, 0);
                } catch (AEADBadTagException authErr) {
                    throw new WrongPasswordOrCorruptException(
                        "Sai mật khẩu hoặc tệp sao lưu đã bị hỏng.",
                        authErr
                    );
                } catch (BadPaddingException | IllegalBlockSizeException authErr) {
                    throw new WrongPasswordOrCorruptException(
                        "Sai mật khẩu hoặc tệp sao lưu đã bị hỏng.",
                        authErr
                    );
                }

                if (maxPlaintextBytes >= 0 && totalPlaintext + plainLen > maxPlaintextBytes) {
                    throw new PlaintextLimitExceededException(
                        "Dữ liệu giải mã vượt quá giới hạn dung lượng cho phép."
                    );
                }
                if (plainLen > 0) {
                    output.write(plainOutBuf, 0, plainLen);
                    totalPlaintext += plainLen;
                }

                if (isFinal) {
                    break;
                }
                if (chunkIndex == Integer.MAX_VALUE) {
                    throw new WrongPasswordOrCorruptException("Số khối dữ liệu vượt giới hạn.");
                }
                chunkIndex++;
                System.arraycopy(nextLenBuf, 0, lenBuf, 0, 4);
            }

            output.flush();
            return totalPlaintext;
        } finally {
            wipe(keyBytes);
            wipe(salt);
            wipe(baseNonce);
            wipe(header);
            wipe(cipherBuf);
            wipe(plainOutBuf);
            wipe(chunkNonce);
            wipe(aad);
        }
    }

    private static void encryptAndWriteChunk(
        Cipher cipher,
        SecretKeySpec keySpec,
        byte[] header,
        byte[] baseNonce,
        byte[] chunkNonce,
        byte[] aad,
        byte[] frameLenBuf,
        byte[] plainBuf,
        int plainLen,
        byte[] cipherOutBuf,
        int chunkIndex,
        boolean isFinal,
        OutputStream output
    ) throws IOException, GeneralSecurityException {
        deriveChunkNonce(baseNonce, chunkIndex, chunkNonce);
        buildAad(header, chunkIndex, isFinal, aad);
        GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, chunkNonce);
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec);
        cipher.updateAAD(aad);
        int cipherLen = cipher.doFinal(plainBuf, 0, plainLen, cipherOutBuf, 0);
        writeIntBE(frameLenBuf, 0, cipherLen);
        output.write(frameLenBuf, 0, 4);
        output.write(cipherOutBuf, 0, cipherLen);
    }

    static byte[] deriveKey(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM);
            SecretKey secretKey = factory.generateSecret(spec);
            return secretKey.getEncoded();
        } catch (NoSuchAlgorithmException fallbackNeeded) {
            // Android API 24-25 may lack PBKDF2WithHmacSHA256 in SecretKeyFactory;
            // fall back to identical RFC 2898 PBKDF2-HMAC-SHA256 using javax.crypto.Mac.
            return pbkdf2HmacSha256Fallback(password, salt, iterations, KEY_BYTES);
        } finally {
            spec.clearPassword();
        }
    }

    static byte[] pbkdf2HmacSha256Fallback(
        char[] password,
        byte[] salt,
        int iterations,
        int keyLengthBytes
    ) throws GeneralSecurityException {
        ByteBuffer encodedBuf = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] passwordBytes = new byte[encodedBuf.remaining()];
        encodedBuf.get(passwordBytes);
        if (encodedBuf.hasArray()) {
            wipe(encodedBuf.array());
        }

        byte[] derived = new byte[keyLengthBytes];
        byte[] saltWithBlock = new byte[salt.length + 4];
        System.arraycopy(salt, 0, saltWithBlock, 0, salt.length);
        byte[] u = null;
        byte[] t = null;
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256_ALGORITHM);
            mac.init(new SecretKeySpec(passwordBytes, HMAC_SHA256_ALGORITHM));
            int hLen = mac.getMacLength();
            int blockCount = (keyLengthBytes + hLen - 1) / hLen;
            int offset = 0;
            for (int block = 1; block <= blockCount; block++) {
                writeIntBE(saltWithBlock, salt.length, block);
                u = mac.doFinal(saltWithBlock);
                t = Arrays.copyOf(u, u.length);
                for (int iter = 2; iter <= iterations; iter++) {
                    byte[] nextU = mac.doFinal(u);
                    wipe(u);
                    u = nextU;
                    for (int j = 0; j < hLen; j++) {
                        t[j] ^= u[j];
                    }
                }
                int copyLen = Math.min(hLen, keyLengthBytes - offset);
                System.arraycopy(t, 0, derived, offset, copyLen);
                offset += copyLen;
                wipe(u);
                wipe(t);
                u = null;
                t = null;
            }
            return derived;
        } finally {
            wipe(passwordBytes);
            wipe(saltWithBlock);
            wipe(u);
            wipe(t);
        }
    }

    private static void deriveChunkNonce(byte[] baseNonce, int chunkIndex, byte[] outNonce) {
        System.arraycopy(baseNonce, 0, outNonce, 0, NONCE_BYTES);
        outNonce[8] = (byte) (baseNonce[8] ^ ((chunkIndex >>> 24) & 0xFF));
        outNonce[9] = (byte) (baseNonce[9] ^ ((chunkIndex >>> 16) & 0xFF));
        outNonce[10] = (byte) (baseNonce[10] ^ ((chunkIndex >>> 8) & 0xFF));
        outNonce[11] = (byte) (baseNonce[11] ^ (chunkIndex & 0xFF));
    }

    private static void buildAad(byte[] header, int chunkIndex, boolean isFinal, byte[] outAad) {
        System.arraycopy(header, 0, outAad, 0, HEADER_SIZE);
        writeIntBE(outAad, HEADER_SIZE, chunkIndex);
        outAad[HEADER_SIZE + 4] = (byte) (isFinal ? 1 : 0);
    }

    private static int readUpTo(InputStream input, byte[] buffer, int offset, int maxLen)
        throws IOException {
        int total = 0;
        while (total < maxLen) {
            int n = input.read(buffer, offset + total, maxLen - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private static void writeIntBE(byte[] target, int offset, int value) {
        target[offset] = (byte) ((value >>> 24) & 0xFF);
        target[offset + 1] = (byte) ((value >>> 16) & 0xFF);
        target[offset + 2] = (byte) ((value >>> 8) & 0xFF);
        target[offset + 3] = (byte) (value & 0xFF);
    }

    private static int readIntBE(byte[] source, int offset) {
        return ((source[offset] & 0xFF) << 24)
            | ((source[offset + 1] & 0xFF) << 16)
            | ((source[offset + 2] & 0xFF) << 8)
            | (source[offset + 3] & 0xFF);
    }
}
