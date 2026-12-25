package me.hyunseob.droidpod;

/**
 * What keeps two DroidPods on one phone apart. With EDITION set, build.sh
 * compiles a copy of this file with other values, and that app installs next
 * to the official one. The classes keep their package either way.
 */
final class Edition {
    private static final String OFFICIAL = "me.hyunseob.droidpod";
    /** What Android calls this app in its settings. */
    static final String NAME = "DroidPod";
    /** The package name this app is installed under. */
    static final String PACKAGE = "me.hyunseob.droidpod";
    /** The app's port on the loopback; the one after it is tsfunnel's. */
    static final int PORT = 18787;
    /** The device name on the tailnet, until the owner picks one. */
    static final String HOSTNAME = "droidpod";
    /** The names to look for on the phone. */
    static final String[] KNOWN = {OFFICIAL, OFFICIAL + ".fold6"};
    /** The project on GitHub whose releases are updates for this app. */
    static final String REPO = "HyunSeob/droidpod";
    /** What a release's tag has before the version, and its files before the tag. */
    static final String TAG = "v";
    static final String FILE = "droidpod";
    /** SHA-256 of the certificate those releases are signed with. */
    static final String CERT = "4ac24d82b120ff2c75f68c7191f7e5bad95e6a05c17b830f05cb9021e6604c60";

    private Edition() {
    }

    /**
     * Whether pkg is another DroidPod. Its screens hold a pairing code and
     * switches as this one's do, so no client gets there, whatever the owner
     * protects.
     */
    static boolean isOther(String pkg) {
        return !PACKAGE.equals(pkg) && (OFFICIAL.equals(pkg) || pkg.startsWith(OFFICIAL + "."));
    }
}
