package io.burkay.kesif;

/** Activity ve servislerin paylastigi tek AVM kamera ornegi. */
public final class Cam {

    private static final BydAvm AVM = new BydAvm();
    private static boolean inited = false;

    private Cam() {
    }

    public static BydAvm avm() {
        return AVM;
    }

    public static synchronized boolean ensureOpen() {
        if (!inited) {
            try {
                BydAvm.init();
            } catch (Throwable ignored) {
            }
            inited = true;
        }
        if (!BydAvm.ready()) return false;
        try {
            return AVM.openFirst();
        } catch (Throwable t) {
            return false;
        }
    }
}
