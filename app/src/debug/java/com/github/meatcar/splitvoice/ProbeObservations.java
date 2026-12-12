package com.github.meatcar.splitvoice;

final class ProbeObservations {
    private String previousSnapshot;
    private boolean usbInput;
    private boolean a2dpOutput;
    private boolean sco;
    private int intervalPeak;
    private int overallPeak;

    boolean observe(String snapshot, boolean usb, boolean a2dp, boolean scoActive) {
        usbInput |= usb;
        a2dpOutput |= a2dp;
        sco |= scoActive;
        boolean changed = !snapshot.equals(previousSnapshot);
        previousSnapshot = snapshot;
        return changed;
    }

    void sample(short sample) {
        int peak = Math.abs((int) sample);
        intervalPeak = Math.max(intervalPeak, peak);
        overallPeak = Math.max(overallPeak, peak);
    }

    int takeIntervalPeak() {
        int peak = intervalPeak;
        intervalPeak = 0;
        return peak;
    }

    int overallPeak() { return overallPeak; }
    boolean usbInput() { return usbInput; }
    boolean a2dpOutput() { return a2dpOutput; }
    boolean sco() { return sco; }
}
