// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.Arrays;

/** R117.1.4 pure-Java strict Ed25519 verification (RFC 8032). No provider dependency. */
public final class ExperimentalEd25519 {
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D = mod(BigInteger.valueOf(-121665)
            .multiply(inv(BigInteger.valueOf(121666))));
    private static final BigInteger SQRT_M1 = mod(BigInteger.valueOf(2)
            .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P));
    private static final Point BASE = decode(encodedBase(), false);

    private ExperimentalEd25519() { }

    static final class Point {
        final BigInteger x, y, z, t;
        Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.x = x; this.y = y; this.z = z; this.t = t;
        }
    }

    private static BigInteger mod(BigInteger x) {
        BigInteger r = x.mod(P);
        return r.signum() < 0 ? r.add(P) : r;
    }

    private static BigInteger inv(BigInteger x) {
        return mod(x).modPow(P.subtract(BigInteger.valueOf(2)), P);
    }

    private static Point identity() {
        return new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);
    }

    private static Point add(Point a, Point b) {
        BigInteger A = mod(a.y.subtract(a.x)).multiply(mod(b.y.subtract(b.x))).mod(P);
        BigInteger B = mod(a.y.add(a.x)).multiply(mod(b.y.add(b.x))).mod(P);
        BigInteger C = mod(a.t.multiply(b.t).mod(P).multiply(D.shiftLeft(1)));
        BigInteger DD = mod(a.z.shiftLeft(1).multiply(b.z));
        BigInteger E = mod(B.subtract(A));
        BigInteger F = mod(DD.subtract(C));
        BigInteger G = mod(DD.add(C));
        BigInteger H = mod(B.add(A));
        return new Point(mod(E.multiply(F)), mod(G.multiply(H)),
                mod(F.multiply(G)), mod(E.multiply(H)));
    }

    private static Point scalarMul(BigInteger s, Point p) {
        Point r = identity();
        for (int i = s.bitLength() - 1; i >= 0; --i) {
            r = add(r, r);
            if (s.testBit(i)) r = add(r, p);
        }
        return r;
    }

    private static boolean isIdentity(Point p) {
        return p.x.signum() == 0 && mod(p.y).equals(mod(p.z));
    }

    private static boolean smallOrder(Point p) {
        Point q = add(add(add(p, p), add(p, p)), add(add(p, p), add(p, p))); // [8]P
        return isIdentity(q);
    }

    private static byte[] encodedBase() {
        byte[] b = new byte[32];
        Arrays.fill(b, (byte) 0x66);
        b[0] = 0x58;
        return b;
    }

    private static BigInteger leToBig(byte[] b, int off, int len) {
        byte[] be = new byte[len];
        for (int i = 0; i < len; ++i) be[i] = b[off + len - 1 - i];
        return new BigInteger(1, be);
    }

    private static byte[] bigToLe32(BigInteger x) {
        byte[] be = x.toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < 32; ++i) {
            int j = be.length - 1 - i;
            out[i] = j >= 0 ? be[j] : 0;
        }
        return out;
    }

    private static Point decode(byte[] s, boolean checkCanonical) {
        if (s == null || s.length != 32) return null;
        int sign = (s[31] & 0xff) >>> 7;
        byte[] yb = Arrays.copyOf(s, 32);
        yb[31] &= 0x7f;
        BigInteger y = leToBig(yb, 0, 32);
        if (y.compareTo(P) >= 0) return null;
        if (!checkCanonical && y.compareTo(P) >= 0) return null;
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger u = mod(y2.subtract(BigInteger.ONE));
        BigInteger v = mod(D.multiply(y2).add(BigInteger.ONE));
        BigInteger a = mod(u.multiply(inv(v)));
        // p == 5 mod 8: sqrt(a) = a^((p+3)/8), optionally multiply by sqrt(-1).
        BigInteger x = a.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        BigInteger vx2 = mod(v.multiply(x).multiply(x));
        if (vx2.equals(u)) {
            // ok
        } else if (vx2.equals(mod(u.negate()))) {
            x = mod(x.multiply(SQRT_M1));
        } else {
            return null;
        }
        if (((x.testBit(0) ? 1 : 0) != sign)) {
            if (x.signum() == 0) return null;
            x = mod(x.negate());
        }
        return new Point(x, y, BigInteger.ONE, mod(x.multiply(y)));
    }

    private static byte[] encode(Point p) {
        if (p.z.signum() == 0) return null;
        BigInteger zi = inv(p.z);
        BigInteger x = mod(p.x.multiply(zi));
        BigInteger y = mod(p.y.multiply(zi));
        byte[] out = bigToLe32(y);
        if (x.testBit(0)) out[31] |= (byte) 0x80;
        return out;
    }

    private static byte[] sha512(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            for (byte[] p : parts) md.update(p);
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-512 unavailable", e);
        }
    }

    public static boolean verify(byte[] publicKey, byte[] message, byte[] signature) {
        if (publicKey == null || publicKey.length != 32 || signature == null
                || signature.length != 64 || message == null) return false;
        Point A = decode(publicKey, true);
        byte[] rBytes = Arrays.copyOfRange(signature, 0, 32);
        Point R = decode(rBytes, true);
        if (A == null || R == null) return false;
        if (smallOrder(A) || smallOrder(R)) return false;
        BigInteger s = leToBig(signature, 32, 32);
        if (s.compareTo(L) >= 0) return false;
        byte[] h = sha512(rBytes, publicKey, message);
        BigInteger k = leToBig(h, 0, 64).mod(L);
        Point lhs = scalarMul(s, BASE);
        Point rhs = add(R, scalarMul(k, A));
        byte[] le = encode(lhs);
        byte[] re = encode(rhs);
        return le != null && re != null && Arrays.equals(le, re);
    }
}