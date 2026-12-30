package ly.count.sdk.java.internal.ai;

import java.util.Map;
import javax.annotation.Nonnull;

/**
 * One AI event that is ready to be recorded.
 */
public final class AiEvent {

    private final String key;
    private final Map<String, Object> segmentation;

    /**
     * Keeps the event.
     *
     * @param key the event key
     * @param segmentation the segmentation, used as given
     */
    public AiEvent(@Nonnull String key, @Nonnull Map<String, Object> segmentation) {
        this.key = key;
        this.segmentation = segmentation;
    }

    /**
     * The key of the event.
     *
     * @return the key
     */
    @Nonnull
    public String key() {
        return key;
    }

    /**
     * The segmentation of the event.
     *
     * @return the segmentation
     */
    @Nonnull
    public Map<String, Object> segmentation() {
        return segmentation;
    }
}
