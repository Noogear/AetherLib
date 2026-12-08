package com.aether.database;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.UUID;

/**
 * Allocation-minimized UUID codecs for {@link UuidStorageMode#BINARY_16} and {@link UuidStorageMode#CHAR_36}.
 */
public final class UuidFastCodec {
    private static final VarHandle LONG_BE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    private static final byte[] HEX_VALUES = new byte[128];

    static {
        Arrays.fill(HEX_VALUES, (byte) -1);
        for (int i = '0'; i <= '9'; i++) {
            HEX_VALUES[i] = (byte) (i - '0');
        }
        for (int i = 'a'; i <= 'f'; i++) {
            HEX_VALUES[i] = (byte) (10 + i - 'a');
        }
        for (int i = 'A'; i <= 'F'; i++) {
            HEX_VALUES[i] = (byte) (10 + i - 'A');
        }
    }

    private UuidFastCodec() {
    }

    public static byte[] toBytes(UUID uuid) {
        byte[] out = new byte[16];
        LONG_BE.set(out, 0, uuid.getMostSignificantBits());
        LONG_BE.set(out, 8, uuid.getLeastSignificantBits());
        return out;
    }

    public static UUID fromBytes(byte[] b) throws SQLException {
        if (b.length != 16) {
            throw new SQLException("Invalid binary UUID length: " + b.length);
        }
        return new UUID((long) LONG_BE.get(b, 0), (long) LONG_BE.get(b, 8));
    }

    public static String format(UUID uuid) {
        // JDK 17-25 UUID.toString() uses JavaLangAccess.fastUUID for a single Latin-1 byte[36] allocation.
        return uuid.toString();
    }

    public static UUID parse(String value) throws SQLException {
        if (value.length() != 36
                || value.charAt(8) != '-'
                || value.charAt(13) != '-'
                || value.charAt(18) != '-'
                || value.charAt(23) != '-') {
            throw new SQLException("Invalid CHAR_36 UUID: " + value);
        }
        long p1 = parseHex(value, 0, 8);
        long p2 = parseHex(value, 9, 4);
        long p3 = parseHex(value, 14, 4);
        long p4 = parseHex(value, 19, 4);
        long p5 = parseHex(value, 24, 12);
        return new UUID((p1 << 32) | (p2 << 16) | p3, (p4 << 48) | p5);
    }

    private static long parseHex(String s, int offset, int digits) throws SQLException {
        long acc = 0L;
        for (int i = 0; i < digits; i++) {
            char c = s.charAt(offset + i);
            int digit = c < 128 ? HEX_VALUES[c] : -1;
            if (digit < 0) {
                throw new SQLException("Invalid hex character in UUID: " + s);
            }
            acc = (acc << 4) | digit;
        }
        return acc;
    }
}
