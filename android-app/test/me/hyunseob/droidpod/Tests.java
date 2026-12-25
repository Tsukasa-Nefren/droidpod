package me.hyunseob.droidpod;

/** Runs the plain-JVM tests: android-app/test.sh. */
public final class Tests {
    public static void main(String[] args) throws Exception {
        LocalLinkTest.run();
        SafeUrlsTest.run();
        SetupExtrasTest.run();
        GuardTextTest.run();
        GuardRowsTest.run();
        SensitiveAppsTest.run();
        OperationLogTest.run();
        BridgeStateTest.run();
        RulesTest.run();
        UpdateRulesTest.run();
        MainUiTest.run();
        VolumePauseTest.run();
        SelectorTest.run();
        ListMergeTest.run();
        LongTextTest.run();
        EditorTextTest.run();
        WindowSlotsTest.run();
        WindowPartsTest.run();
        AppWindowsTest.run();
        InputLocksTest.run();
        PixelSamplerTest.run();
        OcrEngineTest.run();
        FileRulesTest.run();
        EditionTest.run();
        System.out.println(Check.checks + " checks, " + Check.failures + " failed");
        if (Check.failures > 0) System.exit(1);
    }
}
