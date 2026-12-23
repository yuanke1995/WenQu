package com.wenqu.ai.agent.slash;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 斜杠命令注册表：构造期收集全部 {@link SlashCommandProvider}，按名字/别名建索引。
 * <p>新增命令 = 新建一个实现 {@link SlashCommandProvider} 的 Bean，不改本类也不改前端硬编码表；
 * 别名冲突在启动期直接失败（fail-loud，不留「后注册的悄悄覆盖」）。
 *
 * @author yuanke
 */
@Component
public class SlashCommandRegistry {

    private final List<SlashCommandDefinition> definitions;
    private final Map<String, SlashCommandDefinition> byAlias;

    public SlashCommandRegistry(List<SlashCommandProvider> providers) {
        List<SlashCommandDefinition> list = new ArrayList<>();
        Map<String, SlashCommandDefinition> map = new LinkedHashMap<>();
        for (SlashCommandProvider provider : providers) {
            SlashCommandDefinition def = provider.definition();
            list.add(def);
            registerAlias(map, def.name(), def);
            for (String alias : def.aliases()) {
                registerAlias(map, alias, def);
            }
        }
        this.definitions = List.copyOf(list);
        this.byAlias = Map.copyOf(map);
    }

    private static void registerAlias(Map<String, SlashCommandDefinition> map, String alias,
                                      SlashCommandDefinition def) {
        if (alias == null || alias.isBlank()) {
            return;
        }
        SlashCommandDefinition prev = map.putIfAbsent(alias.toLowerCase(Locale.ROOT), def);
        if (prev != null && prev != def) {
            throw new IllegalStateException("斜杠命令别名冲突：" + alias
                    + "（" + prev.name() + " 与 " + def.name() + "）");
        }
    }

    /** 全部命令（按 Bean 收集顺序，目录下发顺序与此一致）。 */
    public List<SlashCommandDefinition> all() {
        return definitions;
    }

    /** 按命令名或别名查找（大小写不敏感）；未知返回 null。 */
    public SlashCommandDefinition find(String nameOrAlias) {
        if (nameOrAlias == null || nameOrAlias.isBlank()) {
            return null;
        }
        return byAlias.get(nameOrAlias.toLowerCase(Locale.ROOT));
    }
}
