// SPDX-License-Identifier: Apache-2.0
/** Enumerate every Unicode scalar removed at the front by the actual JDK String.strip. */
public final class JavaStripProbe {
    public static void main(String[] args) {
        int total = 0;
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) continue;
            String prefix = new String(Character.toChars(cp));
            String path = prefix + "Leaf.java";
            if (!path.strip().equals(path)) {
                System.out.printf("%04X%n", cp);
            }
            total++;
        }
        System.err.println("Unicode scalars checked: " + total);
    }
}
