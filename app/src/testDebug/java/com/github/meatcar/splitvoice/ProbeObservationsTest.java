package com.github.meatcar.splitvoice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ProbeObservationsTest {
    @Test public void reportsOnlyChangesFromThePreviousSnapshot() {
        ProbeObservations observations = new ProbeObservations();

        assertTrue(observations.observe("initial", false, false, false));
        observations.sample((short) 1500);
        assertFalse(observations.observe("initial", false, false, false));
        assertTrue(observations.observe("changed", true, false, false));
        assertTrue(observations.observe("initial", false, false, false));
    }

    @Test public void remembersRoutesObservedAtAnyPointInTheRun() {
        ProbeObservations observations = new ProbeObservations();
        assertFalse(observations.usbInput());
        assertFalse(observations.a2dpOutput());
        assertFalse(observations.sco());

        observations.observe("usb", true, false, false);
        observations.observe("a2dp", false, true, false);
        observations.observe("sco", false, false, true);
        observations.observe("none", false, false, false);

        assertTrue(observations.usbInput());
        assertTrue(observations.a2dpOutput());
        assertTrue(observations.sco());
    }

    @Test public void resetsTheIntervalPeakAndKeepsTheOverallPeak() {
        ProbeObservations observations = new ProbeObservations();
        observations.sample(Short.MIN_VALUE);
        observations.sample((short) 120);
        assertEquals(32768, observations.takeIntervalPeak());
        assertEquals(0, observations.takeIntervalPeak());

        observations.sample((short) -15);
        assertEquals(15, observations.takeIntervalPeak());
        assertEquals(32768, observations.overallPeak());
    }
}
