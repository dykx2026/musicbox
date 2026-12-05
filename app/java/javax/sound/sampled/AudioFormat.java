package javax.sound.sampled;

import java.util.HashMap;
import java.util.Map;

/**
 * 极简 AudioFormat 替身。
 *
 * jump3r（LAME 的纯 Java 移植）只用 AudioFormat 传几条参数，
 * 而 Android 上根本没有 javax.sound.sampled 这套 Java SE API，
 * 所以这里补一个只有构造/getter 的空壳类，让 LameEncoder 能跑起来。
 * 只实现 LameEncoder 真正调用到的方法，不要指望它完整。
 */
public class AudioFormat {

    public static class Encoding {
        public static final Encoding PCM_SIGNED = new Encoding("PCM_SIGNED");
        public static final Encoding PCM_UNSIGNED = new Encoding("PCM_UNSIGNED");
        public static final Encoding PCM_FLOAT = new Encoding("PCM_FLOAT");

        private final String name;

        public Encoding(String name) {
            if (name == null) throw new IllegalArgumentException("name null");
            this.name = name;
        }

        @Override
        public final String toString() { return name; }

        @Override
        public final boolean equals(Object o) {
            return o instanceof Encoding && name.equals(((Encoding) o).name);
        }

        @Override
        public final int hashCode() { return name.hashCode(); }
    }

    private final Encoding encoding;
    private final float sampleRate;
    private final int sampleSizeInBits;
    private final int channels;
    private final int frameSize;
    private final float frameRate;
    private final boolean bigEndian;
    private final Map<String, Object> properties;

    public AudioFormat(float sampleRate, int sampleSizeInBits, int channels,
                       boolean signed, boolean bigEndian) {
        this(signed ? Encoding.PCM_SIGNED : Encoding.PCM_UNSIGNED,
                sampleRate, sampleSizeInBits, channels,
                (channels > 0 && sampleSizeInBits > 0) ? (channels * sampleSizeInBits + 7) / 8 : -1,
                sampleRate, bigEndian, null);
    }

    public AudioFormat(Encoding encoding, float sampleRate, int sampleSizeInBits,
                       int channels, int frameSize, float frameRate,
                       boolean bigEndian) {
        this(encoding, sampleRate, sampleSizeInBits, channels, frameSize, frameRate, bigEndian, null);
    }

    public AudioFormat(Encoding encoding, float sampleRate, int sampleSizeInBits,
                       int channels, int frameSize, float frameRate,
                       boolean bigEndian, Map<String, Object> properties) {
        this.encoding = encoding;
        this.sampleRate = sampleRate;
        this.sampleSizeInBits = sampleSizeInBits;
        this.channels = channels;
        this.frameSize = frameSize;
        this.frameRate = frameRate;
        this.bigEndian = bigEndian;
        this.properties = (properties == null)
                ? new HashMap<String, Object>() : new HashMap<String, Object>(properties);
    }

    public Encoding getEncoding() { return encoding; }
    public float getSampleRate() { return sampleRate; }
    public int getSampleSizeInBits() { return sampleSizeInBits; }
    public int getChannels() { return channels; }
    public int getFrameSize() { return frameSize; }
    public float getFrameRate() { return frameRate; }
    public boolean isBigEndian() { return bigEndian; }

    public Map<String, Object> properties() { return new HashMap<String, Object>(properties); }
    public Object getProperty(String key) { return properties.get(key); }

    @Override
    public String toString() {
        return "AudioFormat(" + encoding + ", " + sampleRate + " Hz, "
                + sampleSizeInBits + " bit, " + channels + " ch)";
    }
}
