package eu.darkbot.api.utils;

public final class Version {
    public static final Version ZERO = new Version(0, 0, 0);
    private final int major;
    private final int minor;
    private final int patch;

    public Version(final int major, final int minor, final int patch) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }
}
