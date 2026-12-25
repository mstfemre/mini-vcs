// Computes SHA-256 by processing consecutive blocks of the input.
public class Sha256 {
    private static final int BLOCK_SIZE = 64;
    private static final String HEX_DIGITS = "0123456789abcdef";
    private static final int[] ROUND_CONSTANTS = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    };

    private final int[] state = {
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
    };
    private final int[] words = new int[BLOCK_SIZE];
    private final byte[] pending = new byte[BLOCK_SIZE];
    private int pendingLength;

    private Sha256() {
    }

    public static String hex(byte[] prefix, byte[] data, int off, int len) {
        if (off < 0 || len < 0 || off > data.length - len) {
            throw new VcsException("Invalid SHA-256 data range");
        }
        Sha256 hash = new Sha256();
        hash.update(prefix, 0, prefix.length);
        hash.update(data, off, len);
        hash.finish(((long) prefix.length + len) * 8);

        StringBuilder hex = new StringBuilder(64);
        for (int word : hash.state) {
            for (int shift = 28; shift >= 0; shift -= 4) {
                hex.append(HEX_DIGITS.charAt((word >>> shift) & 15));
            }
        }
        return hex.toString();
    }

    private void update(byte[] data, int offset, int length) {
        if (pendingLength != 0) {
            int copyLength = Math.min(length, BLOCK_SIZE - pendingLength);
            System.arraycopy(data, offset, pending, pendingLength, copyLength);
            pendingLength += copyLength;
            offset += copyLength;
            length -= copyLength;
            if (pendingLength < BLOCK_SIZE) {
                return;
            }
            compress(pending, 0);
            pendingLength = 0;
        }
        while (length >= BLOCK_SIZE) {
            compress(data, offset);
            offset += BLOCK_SIZE;
            length -= BLOCK_SIZE;
        }
        System.arraycopy(data, offset, pending, 0, length);
        pendingLength = length;
    }

    // Append the padding bit and encode the original bit count in the last block.
    private void finish(long bitCount) {
        pending[pendingLength++] = (byte) 0x80;
        if (pendingLength > BLOCK_SIZE - 8) {
            while (pendingLength < BLOCK_SIZE) {
                pending[pendingLength++] = 0;
            }
            compress(pending, 0);
            pendingLength = 0;
        }
        while (pendingLength < BLOCK_SIZE - 8) {
            pending[pendingLength++] = 0;
        }
        for (int shift = 56; shift >= 0; shift -= 8) {
            pending[pendingLength++] = (byte) (bitCount >>> shift);
        }
        compress(pending, 0);
    }

    // Expand the block into the message schedule and run the 64 SHA-256 rounds.
    private void compress(byte[] data, int offset) {
        for (int index = 0; index < 16; index++) {
            words[index] = ((data[offset] & 255) << 24) | ((data[offset + 1] & 255) << 16)
                    | ((data[offset + 2] & 255) << 8) | (data[offset + 3] & 255);
            offset += 4;
        }
        for (int index = 16; index < words.length; index++) {
            int x = words[index - 15];
            int y = words[index - 2];
            int sigma0 = Integer.rotateRight(x, 7) ^ Integer.rotateRight(x, 18) ^ (x >>> 3);
            int sigma1 = Integer.rotateRight(y, 17) ^ Integer.rotateRight(y, 19) ^ (y >>> 10);
            words[index] = words[index - 16] + sigma0 + words[index - 7] + sigma1;
        }

        int a = state[0];
        int b = state[1];
        int c = state[2];
        int d = state[3];
        int e = state[4];
        int f = state[5];
        int g = state[6];
        int h = state[7];
        for (int round = 0; round < words.length; round++) {
            int sum1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
            int choice = (e & f) ^ (~e & g);
            int first = h + sum1 + choice + ROUND_CONSTANTS[round] + words[round];
            int sum0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
            int majority = (a & b) ^ (a & c) ^ (b & c);
            int second = sum0 + majority;

            h = g;
            g = f;
            f = e;
            e = d + first;
            d = c;
            c = b;
            b = a;
            a = first + second;
        }
        state[0] += a;
        state[1] += b;
        state[2] += c;
        state[3] += d;
        state[4] += e;
        state[5] += f;
        state[6] += g;
        state[7] += h;
    }
}
