package ly.count.sdk.java.internal.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import ly.count.sdk.java.Config;
import ly.count.sdk.java.internal.Utils;

/**
 * Init time options of AI observability, reachable through {@link Config#ai}. A value that is not valid keeps the
 * default, and the SDK logs why when it starts.
 */
public class ConfigAi {

    static final int MAX_TEXT_LENGTH = 8192;
    static final int DEFAULT_PREVIEW_LENGTH = 200;
    static final int DEFAULT_PARAM_VALUE_LENGTH = 1024;

    private final Config config;
    protected int observabilityLevel = 0;
    protected int textPreviewLength = DEFAULT_PREVIEW_LENGTH;
    protected int paramValueLength = DEFAULT_PARAM_VALUE_LENGTH;
    protected String environment = "production";
    protected String source = "api";
    protected List<String> tags = Collections.emptyList();
    protected final Map<String, AiModelPrice> modelPrices = new LinkedHashMap<>();
    protected Supplier<String> runIdProvider = null;
    protected Consumer<AiPromptInfo> promptCallback = null;
    protected Supplier<String> deviceIdProvider = null;
    final List<String> warnings = new ArrayList<>();

    /**
     * Creates the AI options of a configuration, with their defaults.
     *
     * @param config the configuration the setters return
     */
    public ConfigAi(Config config) {
        this.config = config;
    }

    /**
     * Set what leaves the app: 0 (default) the interactions only, 1 adds one event for each tool call, 2 adds the
     * tool argument values, the error texts of tools, and the text previews of prompts and answers.
     *
     * @param level 0, 1 or 2
     * @return the same config object for convenient linking
     */
    public synchronized Config setObservabilityLevel(int level) {
        if (level < 0 || level > 2) {
            warn("setObservabilityLevel", "the level must be 0, 1 or 2, [" + level + "] is ignored");
        } else {
            observabilityLevel = level;
        }
        return config;
    }

    /**
     * Set the most characters a text preview keeps, the cut marker included (default 200, at most 8192).
     *
     * @param length the length, at least 1
     * @return the same config object for convenient linking
     */
    public synchronized Config setTextPreviewLength(int length) {
        Integer checked = length("setTextPreviewLength", length);
        if (checked != null) {
            textPreviewLength = checked;
        }
        return config;
    }

    /**
     * Set the most characters one tool argument value keeps, the cut marker included (default 1024, at most 8192).
     * One large argument can make a request the server refuses, with every event in it.
     *
     * @param length the length, at least 1
     * @return the same config object for convenient linking
     */
    public synchronized Config setParamValueLength(int length) {
        Integer checked = length("setParamValueLength", length);
        if (checked != null) {
            paramValueLength = checked;
        }
        return config;
    }

    /**
     * Label every AI event with the deployment, for example "production" (default) or "staging".
     *
     * @param environment the label, not empty
     * @return the same config object for convenient linking
     */
    public synchronized Config setEnvironment(String environment) {
        if (Utils.isEmptyOrNull(environment) || environment.trim().isEmpty()) {
            warn("setEnvironment", "the value must be a non-empty string, it is ignored");
        } else {
            this.environment = environment;
        }
        return config;
    }

    /**
     * Label every AI event with the kind of traffic, for example "api" (default), "chat", "batch" or "agent".
     *
     * @param source the label, not empty
     * @return the same config object for convenient linking
     */
    public synchronized Config setSource(String source) {
        if (Utils.isEmptyOrNull(source) || source.trim().isEmpty()) {
            warn("setSource", "the value must be a non-empty string, it is ignored");
        } else {
            this.source = source;
        }
        return config;
    }

    /**
     * Label every AI event with tags, for example for cost attribution. A tag that is empty is left out.
     *
     * @param tags the tags
     * @return the same config object for convenient linking
     */
    public synchronized Config setTags(String... tags) {
        if (tags == null) {
            warn("setTags", "the tags must not be null, the value is ignored");
            return config;
        }
        List<String> valid = new ArrayList<>();
        for (String tag : tags) {
            if (tag != null && !tag.trim().isEmpty()) {
                valid.add(tag);
            }
        }
        if (valid.size() < tags.length) {
            warn("setTags", "a tag that is not a non-empty string is left out");
        }
        this.tags = Collections.unmodifiableList(valid);
        return config;
    }

    /**
     * Add or change the price of a model in US dollars per 1,000,000 tokens. The name also covers every longer name,
     * such as a dated version of the model. For a model in the SDK's price table the rates given replace the table's;
     * for another model a rate not given is 0. A later change of the price object has no effect.
     *
     * @param model the model, not empty
     * @param price the price, with at least one rate of at least 0
     * @return the same config object for convenient linking
     */
    public synchronized Config setModelPrice(String model, AiModelPrice price) {
        if (Utils.isEmptyOrNull(model) || model.trim().isEmpty()) {
            warn("setModelPrice", "the model must be a non-empty string, the price is ignored");
            return config;
        }
        if (!isValid(price)) {
            warn("setModelPrice", "the price needs at least one rate, each a number of at least 0, it is ignored");
            return config;
        }
        modelPrices.put(model, price.copy());
        return config;
    }

    /**
     * Set a function that returns the app's own ID of the current run. The SDK calls it once for each generation that
     * has no run ID; {@code null} or an empty answer makes the SDK generate one.
     *
     * @param provider the function
     * @return the same config object for convenient linking
     */
    public synchronized Config setRunIdProvider(Supplier<String> provider) {
        if (provider == null) {
            warn("setRunIdProvider", "the provider is null, it is ignored");
        } else {
            runIdProvider = provider;
        }
        return config;
    }

    /**
     * Set a function that gets the IDs of each recorded generation, for example to rate its answer later.
     *
     * @param callback the function
     * @return the same config object for convenient linking
     */
    public synchronized Config setPromptCallback(Consumer<AiPromptInfo> callback) {
        if (callback == null) {
            warn("setPromptCallback", "the callback is null, it is ignored");
        } else {
            promptCallback = callback;
        }
        return config;
    }

    /**
     * Backend mode only: set a function that returns the device ID of the user the current request serves, for
     * example from a thread local that a web filter sets. It is asked when a call gives no device ID.
     *
     * @param provider the function
     * @return the same config object for convenient linking
     */
    public synchronized Config setDeviceIdProvider(Supplier<String> provider) {
        if (provider == null) {
            warn("setDeviceIdProvider", "the provider is null, it is ignored");
        } else {
            deviceIdProvider = provider;
        }
        return config;
    }

    /**
     * The warnings of the values that were ignored, for the SDK to log when it starts.
     *
     * @return a copy of the warnings
     */
    synchronized List<String> takeWarnings() {
        return new ArrayList<>(warnings);
    }

    /**
     * Checks a text length: below 1 is ignored, above the maximum is cut to it.
     *
     * @param method the setter, for the warning
     * @param value the length given
     * @return the length to use, {@code null} to keep the current one
     */
    private Integer length(String method, int value) {
        if (value < 1) {
            warn(method, "the length must be a whole number of at least 1, [" + value + "] is ignored");
            return null;
        }
        if (value > MAX_TEXT_LENGTH) {
            warn(method, "the length is above " + MAX_TEXT_LENGTH + ", that maximum is used");
            return MAX_TEXT_LENGTH;
        }
        return value;
    }

    /**
     * Whether a price has at least one rate and every rate it has is a finite number of at least 0.
     *
     * @param price the price
     * @return {@code true} when the price can be used
     */
    private static boolean isValid(AiModelPrice price) {
        if (price == null) {
            return false;
        }
        Double[] rates = { price.inputPerMillion, price.outputPerMillion, price.cacheReadPerMillion, price.cacheWritePerMillion, price.reasoningPerMillion };
        boolean any = false;
        for (Double rate : rates) {
            if (rate == null) {
                continue;
            }
            if (rate.isNaN() || rate.isInfinite() || rate < 0) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /**
     * Keeps a warning about an ignored value.
     *
     * @param method the setter
     * @param reason why the value was ignored
     */
    private void warn(String method, String reason) {
        warnings.add("[ConfigAi] " + method + ", " + reason);
    }
}
