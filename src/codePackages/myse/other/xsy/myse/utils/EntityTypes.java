package other.xsy.myse.utils;

import com.rkhd.platform.sdk.exception.CustomConfigException;
import com.rkhd.platform.sdk.service.CustomConfigService;

import java.util.Map;

/** 读取本模块必需的 entityType 配置。可选配置由调用方自行降级。 */
public final class EntityTypes {
    private final Map<String, String> config;

    public EntityTypes() {
        try {
            config = CustomConfigService.instance().getConfigSet("entityType");
        } catch (CustomConfigException e) {
            throw new IllegalStateException("读取 entityType 配置失败", e);
        }
    }

    public Long required(String key) {
        try {
            return Long.valueOf(config == null ? null : config.get(key));
        } catch (NumberFormatException e) {
            throw new IllegalStateException("entityType." + key + " 缺失或不是有效 ID", e);
        }
    }
}
