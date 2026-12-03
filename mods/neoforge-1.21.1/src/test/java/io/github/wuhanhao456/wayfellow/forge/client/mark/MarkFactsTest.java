package io.github.wuhanhao456.wayfellow.forge.client.mark;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MarkFactsTest {
    private static final Function<String, String> NAMES = id -> switch (id) {
        case "minecraft:iron_ingot" -> "铁锭";
        case "minecraft:coal" -> "煤炭";
        case "minecraft:water" -> "水";
        default -> id;
    };

    @Test
    void blockFactsDescribeContainerTanksStateAndTool() {
        List<String> facts = MarkFacts.build("block", JsonParser.parseString("""
            {"container":{"slots":27,"usedSlots":3,"kinds":14,"total":80,
              "items":[{"id":"minecraft:iron_ingot","count":64},{"id":"minecraft:coal","count":16}]},
             "tanks":[{"fluid":"minecraft:water","amount":1000,"capacity":4000},{"fluid":"empty","amount":0,"capacity":1000}],
             "state":{"facing":"north","lit":"false"},
             "hardness":2.5,"tool":"axe","needsTool":false,"redstonePower":0,"distance":4.25}
            """).getAsJsonObject(), NAMES, NAMES);
        assertEquals("容器：27 格，已用 3 格；铁锭×64、煤炭×16 等 14 种", facts.get(0));
        assertEquals("储罐：水 1000/4000 mB；空 0/1000 mB", facts.get(1));
        assertEquals("方块状态：facing=north, lit=false", facts.get(2));
        assertEquals("硬度 2.5，适合用斧", facts.get(3));
        assertEquals("红石信号 0", facts.get(4));
        assertEquals("离玩家 4.3 格", facts.get(5));
    }

    @Test
    void hiddenContainersAndUnavailableDetailsAreExplained() {
        List<String> hidden = MarkFacts.build("block", JsonParser.parseString("""
            {"contentsHidden":"not-visible","hardness":-1}
            """).getAsJsonObject(), NAMES, NAMES);
        assertEquals(List.of("容器：看不到这个方块，内容未显示", "无法破坏"), hidden);
        List<String> far = MarkFacts.build("entity", JsonParser.parseString("""
            {"unavailable":"too-far","distance":120}
            """).getAsJsonObject(), NAMES, NAMES);
        assertEquals(List.of("距离太远，服务器只给出位置", "离玩家 120 格"), far);
    }

    @Test
    void entityFactsAreBoundedInCountAndLength() {
        List<String> facts = MarkFacts.build("entity", JsonParser.parseString("""
            {"health":7.5,"maxHealth":20,"armor":4,"hostile":true,"baby":true,"breedCooldown":true,"owner":"Alice",
             "mainHand":"minecraft:coal","armorItems":["minecraft:coal"],"item":"minecraft:coal","count":3,
             "profession":"minecraft:farmer","villagerLevel":2,"riding":"%s","companion":"Codex","player":"Bob","distance":3}
            """.formatted("x".repeat(400))).getAsJsonObject(), NAMES, NAMES);
        assertEquals(MarkFacts.MAX_FACTS, facts.size());
        assertEquals("这是伙伴 Codex", facts.get(0));
        assertEquals("生命 7.5/20，护甲 4", facts.get(2));
        assertTrue(facts.stream().allMatch(fact -> fact.length() <= MarkFacts.MAX_FACT_LENGTH));
    }
}
