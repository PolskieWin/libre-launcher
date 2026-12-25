package org.libre.launcher.modding;

public class ComparableVersionString implements Comparable<ComparableVersionString> {
    private int major;
    private int minor;
    private int patch;
    private final String original;
    private final boolean isValid;

    private ComparableVersionString(String str) {
        this.original = str;
        this.isValid = false;
    }

    public ComparableVersionString(String original, int major, int minor, int patch) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.original = original;
        this.isValid = true;
    }

    @Override
    public int compareTo(ComparableVersionString str) {
        if (!this.isValid && !str.isValid) {
            return this.original.compareTo(str.original);
        }
        if (!this.isValid) return -1;
        if (!str.isValid) return 1;

        if (this.major != str.major) return Integer.compare(this.major, str.major);
        if (this.minor != str.minor) return Integer.compare(this.minor, str.minor);
        if (this.patch != str.patch) return Integer.compare(this.patch, str.patch);
        return this.original.compareTo(str.original);
    }

    public String getOriginal() {
        return original;
    }

    /**
     * @return the original but if the patch was .0 it will not include it, e.g.
     *         "1.20.0" -> "1.20"
     */
    public String getProper() {
        if(!this.isValid) return original;

        StringBuilder sb = new StringBuilder();
        sb.append(major);
        sb.append('.');
        sb.append(minor);
        if(patch != 0) {
            sb.append('.');
            sb.append(patch);
        }
        return sb.toString();
    }

    public boolean isValid() {
        return isValid;
    }

    public static ComparableVersionString parse(String str) {
        if (str == null) return new ComparableVersionString("");
        String parsed = org.libre.launcher.RustManifestParser.parseComparableVersion(str);
        if (parsed == null || parsed.isEmpty()) return new ComparableVersionString(str);
        String[] parts = parsed.split(":");
        if (parts.length != 3) return new ComparableVersionString(str);
        try {
            return new ComparableVersionString(
                    str,
                    Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])
            );
        } catch (NumberFormatException e) {
            return new ComparableVersionString(str);
        }
    }
}