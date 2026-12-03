package io.github.wuhanhao456.wayfellow.forge.client.mark;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Short readable lines about a mark, built from the server's details. The AI
 * gets both these lines and the raw details; the lines are what the player
 * sees in the mark list and what goes into prompts.
 */
public final class MarkFacts {
    static final int MAX_FACTS = 12;
    static final int MAX_FACT_LENGTH = 200;

    private static final Map<String, String> TOOLS = Map.of(
        "pickaxe", "镐", "axe", "斧", "shovel", "锹", "hoe", "锄");
    private static final Map<String, String> TIERS = Map.of(
        "stone", "石质及以上", "iron", "铁质及以上", "diamond", "钻石及以上");
    private static final Map<String, String> UNAVAILABLE = Map.of(
        "too-far", "距离太远，服务器只给出位置",
        "not-loaded", "所在区块未加载",
        "other-dimension", "不在当前维度",
        "gone", "已经不在了",
        "unknown-kind", "无法识别");

    private MarkFacts() {
    }

    /**
     * @param itemName  item id → display name (falls back to the id)
     * @param fluidName fluid id → display name
     */
    public static List<String> build(String kind, JsonObject details, Function<String, String> itemName, Function<String, String> fluidName) {
        List<String> facts = new ArrayList<>();
        if (details == null) return facts;
        if (details.has("unavailable")) {
            String reason = details.get("unavailable").getAsString();
            facts.add(UNAVAILABLE.getOrDefault(reason, "详细信息不可用"));
        }
        if ("block".equals(kind)) blockFacts(details, facts, itemName, fluidName);
        else entityFacts(details, facts, itemName);
        if (details.has("distance")) facts.add("离玩家 " + number(details.get("distance")) + " 格");
        List<String> bounded = new ArrayList<>();
        for (String fact : facts) {
            if (bounded.size() >= MAX_FACTS) break;
            bounded.add(fact.length() > MAX_FACT_LENGTH ? fact.substring(0, MAX_FACT_LENGTH - 1) + "…" : fact);
        }
        return bounded;
    }

    private static void blockFacts(JsonObject details, List<String> facts, Function<String, String> itemName, Function<String, String> fluidName) {
        if (details.has("container")) {
            JsonObject container = details.getAsJsonObject("container");
            int slots = container.get("slots").getAsInt();
            int used = container.get("usedSlots").getAsInt();
            if (used == 0) {
                facts.add("容器：" + slots + " 格，空的");
            } else {
                StringBuilder line = new StringBuilder("容器：").append(slots).append(" 格，已用 ").append(used).append(" 格；");
                List<String> parts = new ArrayList<>();
                for (JsonElement element : container.getAsJsonArray("items")) {
                    JsonObject item = element.getAsJsonObject();
                    parts.add(itemName.apply(item.get("id").getAsString()) + "×" + item.get("count").getAsLong());
                }
                line.append(String.join("、", parts));
                int kinds = container.get("kinds").getAsInt();
                if (kinds > parts.size()) line.append(" 等 ").append(kinds).append(" 种");
                facts.add(line.toString());
            }
        } else if (details.has("contentsHidden")) {
            String reason = details.get("contentsHidden").getAsString();
            facts.add(reason.equals("not-visible") ? "容器：看不到这个方块，内容未显示" : "容器：服务器不允许查看内容");
        }
        if (details.has("tanks")) {
            List<String> tanks = new ArrayList<>();
            for (JsonElement element : details.getAsJsonArray("tanks")) {
                JsonObject tank = element.getAsJsonObject();
                String fluid = tank.get("fluid").getAsString();
                tanks.add((fluid.equals("empty") ? "空" : fluidName.apply(fluid)) + " " + tank.get("amount").getAsLong()
                    + "/" + tank.get("capacity").getAsLong() + " mB");
            }
            if (!tanks.isEmpty()) facts.add("储罐：" + String.join("；", tanks));
        }
        if (details.has("energy")) {
            JsonObject energy = details.getAsJsonObject("energy");
            facts.add("能量：" + energy.get("stored").getAsLong() + "/" + energy.get("capacity").getAsLong() + " FE");
        }
        if (details.has("state")) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, JsonElement> entry : details.getAsJsonObject("state").entrySet()) {
                parts.add(entry.getKey() + "=" + entry.getValue().getAsString());
            }
            if (!parts.isEmpty()) facts.add("方块状态：" + String.join(", ", parts));
        }
        if (details.has("hardness")) {
            double hardness = details.get("hardness").getAsDouble();
            if (hardness < 0) {
                facts.add("无法破坏");
            } else {
                StringBuilder line = new StringBuilder("硬度 ").append(number(details.get("hardness")));
                if (details.has("tool")) line.append("，适合用").append(TOOLS.getOrDefault(details.get("tool").getAsString(), details.get("tool").getAsString()));
                if (details.has("toolTier")) line.append("（").append(TIERS.getOrDefault(details.get("toolTier").getAsString(), details.get("toolTier").getAsString())).append("）");
                if (details.has("needsTool") && details.get("needsTool").getAsBoolean()) line.append("，空手挖不掉落");
                facts.add(line.toString());
            }
        }
        if (details.has("redstonePower")) facts.add("红石信号 " + details.get("redstonePower").getAsInt());
        if (details.has("biome")) facts.add("生物群系 " + details.get("biome").getAsString());
    }

    private static void entityFacts(JsonObject details, List<String> facts, Function<String, String> itemName) {
        if (details.has("companion")) facts.add("这是伙伴 " + details.get("companion").getAsString());
        if (details.has("player")) facts.add("玩家 " + details.get("player").getAsString());
        if (details.has("health") && details.has("maxHealth")) {
            facts.add("生命 " + number(details.get("health")) + "/" + number(details.get("maxHealth"))
                + (details.has("armor") ? "，护甲 " + details.get("armor").getAsInt() : ""));
        }
        if (details.has("hostile") && details.get("hostile").getAsBoolean()) facts.add("敌对生物");
        if (details.has("baby") && details.get("baby").getAsBoolean()) facts.add("幼年");
        if (details.has("breedCooldown") && details.get("breedCooldown").getAsBoolean()) facts.add("繁殖冷却中");
        if (details.has("ownedByYou") && details.get("ownedByYou").getAsBoolean()) facts.add("属于玩家自己");
        else if (details.has("owner")) facts.add("主人 " + details.get("owner").getAsString());
        if (details.has("mainHand")) facts.add("主手 " + itemName.apply(details.get("mainHand").getAsString()));
        if (details.has("armorItems")) {
            List<String> armor = new ArrayList<>();
            details.getAsJsonArray("armorItems").forEach(element -> armor.add(itemName.apply(element.getAsString())));
            facts.add("穿着 " + String.join("、", armor));
        }
        if (details.has("item")) facts.add("掉落物 " + itemName.apply(details.get("item").getAsString()) + "×" + details.get("count").getAsInt());
        if (details.has("profession")) {
            facts.add("职业 " + details.get("profession").getAsString().replace("minecraft:", "")
                + "，等级 " + details.get("villagerLevel").getAsInt());
        }
        if (details.has("riding")) facts.add("骑着 " + details.get("riding").getAsString());
    }

    private static String number(JsonElement value) {
        double number = value.getAsDouble();
        return number == Math.rint(number) ? Long.toString((long) number) : String.format(java.util.Locale.ROOT, "%.1f", number);
    }
}
