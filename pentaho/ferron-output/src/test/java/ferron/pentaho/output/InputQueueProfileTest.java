package ferron.pentaho.output;

public final class InputQueueProfileTest {
    public static void main(String[] args) {
        InputQueueProfile profile = new InputQueueProfile();
        for (int i = 0; i < 515; i++) {
            boolean due = profile.sampleDue();
            if (due != (i % 257 == 0)) throw new AssertionError("Sampling interval");
            if (due) profile.sample(i / 257);
        }
        profile.received(999999);
        profile.received(1000000);
        profile.received(3000000);
        if (!profile.toString().equals("queueSamples=3 emptySamples=1 depthSum=3 peakDepth=2"
                + " slowReads=2 slowReadNs=4000000 maxReadNs=3000000"))
            throw new AssertionError(profile);
        System.out.println("Input queue profile passed");
    }
}
