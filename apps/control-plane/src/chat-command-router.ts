import {
  MAX_ITEM_COUNT,
  taskSpecSchema,
  type Capability,
  type ChatControlSettings,
  type ChatLinkStatus,
  type Companion,
  type CompanionAction,
  type InventoryItem,
  type TaskSpec,
} from "@mc/protocol";
import type { ControlService, IncomingChatDecision, IncomingChatInput, InboxItem } from "./control-service.js";

export interface ChatTriggerMatch {
  addressed: boolean;
  via: "prefix" | "mention" | "none";
  triggered: boolean;
  body: string;
}

export type ParsedChatCommand =
  | { kind: "stop"; replaceExisting: true }
  | { kind: "control"; action: CompanionAction; replaceExisting: boolean; reply: string }
  | { kind: "go-home"; replaceExisting: boolean }
  | { kind: "task"; spec: TaskSpec; replaceExisting: boolean; reply: string; requiredCapability: Capability }
  | { kind: "ping" };

const TASK_CAPABILITY: Partial<Record<TaskSpec["kind"], Capability>> = {
  follow: "follow",
  guard: "combat",
  move: "move",
  gather: "gather",
  craft: "craft",
  smelt: "smelt",
  farm: "farm",
  store: "storage",
  "organize-storage": "storage",
  "provision-food": "gather",
  fish: "fish",
  sleep: "sleep",
  explore: "move",
  combat: "combat",
};

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/gu, "\\$&");
}

function uniqueCompanionNames(names: readonly string[]): string[] {
  const seen = new Set<string>();
  const unique: string[] = [];
  for (const raw of names) {
    const trimmed = raw.trim();
    if (!trimmed) continue;
    const key = trimmed.toLocaleLowerCase("en-US");
    if (seen.has(key)) continue;
    seen.add(key);
    unique.push(trimmed);
  }
  unique.sort((a, b) => b.length - a.length);
  return unique;
}

/**
 * Checks whether an incoming owner chat line addresses the companion and
 * whether it passes the active trigger mode. Uses ASCII word boundaries so a
 * short name like "wu" never matches "wuhanhao" or "@wuhanhao".
 */
export function matchChatTrigger(
  text: string,
  settings: Pick<ChatControlSettings, "triggerMode" | "nearbyRadius">,
  companionNames: readonly string[],
  ownerDistance: number | null,
): ChatTriggerMatch {
  const trimmed = text.trim();
  const names = uniqueCompanionNames(companionNames);
  let via: ChatTriggerMatch["via"] = "none";
  let body = trimmed;

  for (const name of names) {
    const escaped = escapeRegExp(name);
    const endsAsciiWord = /[A-Za-z0-9_]$/u.test(name);
    const tailGuard = endsAsciiWord ? "(?![A-Za-z0-9_])" : "";
    const leadingAt = new RegExp(`^@${escaped}${tailGuard}[\\s,，:：、!！?？~～]*`, "iu");
    const leadingBare = endsAsciiWord
      ? new RegExp(`^${escaped}${tailGuard}(?:[\\s,，:：、!！?？~～]+|(?=[\\u4e00-\\u9fff])|$)`, "iu")
      : new RegExp(`^${escaped}(?:[\\s,，:：、!！?？~～]+|(?=[\\u4e00-\\u9fffA-Za-z0-9_])|$)`, "iu");
    if (leadingAt.test(trimmed)) {
      via = "prefix";
      body = trimmed.replace(leadingAt, "").trim();
      break;
    }
    if (leadingBare.test(trimmed)) {
      via = "prefix";
      body = trimmed.replace(leadingBare, "").trim();
      break;
    }
  }

  for (const name of names) {
    const escaped = escapeRegExp(name);
    const endsAsciiWord = /[A-Za-z0-9_]$/u.test(name);
    const tailGuard = endsAsciiWord ? "(?![A-Za-z0-9_])" : "";
    const mentionRegex = new RegExp(`(?<![A-Za-z0-9_])@${escaped}${tailGuard}[\\s,，:：、]*`, "giu");
    if (mentionRegex.test(body)) {
      if (via === "none") via = "mention";
      body = body.replace(mentionRegex, " ").replace(/\s+/gu, " ").trim();
    }
  }

  const addressed = via !== "none";
  let triggered: boolean;
  switch (settings.triggerMode) {
    case "all":
      triggered = true;
      break;
    case "mention":
      triggered = addressed;
      break;
    case "prefix":
      triggered = via === "prefix";
      break;
    case "nearby":
      triggered = addressed || (ownerDistance !== null && Number.isFinite(ownerDistance) && ownerDistance <= settings.nearbyRadius);
      break;
  }

  return { addressed, via, triggered, body };
}

const CN_DIGITS: Record<string, number> = {
  零: 0,
  一: 1,
  二: 2,
  两: 2,
  三: 3,
  四: 4,
  五: 5,
  六: 6,
  七: 7,
  八: 8,
  九: 9,
};

function parseSmallCount(raw: string | undefined, unit: string | undefined, fallback: number, max: number): number {
  if (!raw) {
    if (unit === "组") return Math.min(max, 64);
    return fallback;
  }
  const trimmed = raw.trim();
  if (trimmed === "半组") return Math.min(max, 32);
  let value = NaN;
  if (/^\d+$/u.test(trimmed)) {
    value = Number.parseInt(trimmed, 10);
  } else if (trimmed === "十") {
    value = 10;
  } else if (trimmed === "百" || trimmed === "一百") {
    value = 100;
  } else if (/^[一二两三四五六七八九]?十[一二三四五六七八九]?$/u.test(trimmed)) {
    const [tensPart, onesPart] = trimmed.split("十");
    const tens = tensPart ? (CN_DIGITS[tensPart] ?? 1) : 1;
    const ones = onesPart ? (CN_DIGITS[onesPart] ?? 0) : 0;
    value = tens * 10 + ones;
  } else if (trimmed in CN_DIGITS) {
    value = CN_DIGITS[trimmed]!;
  }
  if (!Number.isFinite(value) || value < 1) return fallback;
  if (unit === "组") value *= 64;
  return Math.max(1, Math.min(max, value));
}

function cleanClause(raw: string): string {
  let text = raw.trim();
  let previous: string;
  do {
    previous = text;
    text = text.replace(/[\s！!？?~～。,，；;]+$/gu, "");
    text = text.replace(/(?<![A-Za-z0-9_])(?:吧|呀|啊|呢|嘛|哦|啦|咯)$/gu, "");
  } while (text !== previous);
  return text.trim();
}

function stripLeadingPolite(text: string): { text: string; deliverToSender: boolean } {
  const deliverToSender = /^(?:请|麻烦(?:你)?|你)?(?:帮我|给我|替我)/u.test(text)
    || /(?:给我|交给我|拿给我|送给我|make me|craft me)/iu.test(text);
  const stripped = text
    .replace(/^(?:(?:请|麻烦(?:你)?|你能|能不能|可以|你)\s*)+/iu, "")
    .replace(/^(?:(?:帮我|帮忙|替我|给我)\s*)+/iu, "")
    .trim();
  return { text: stripped, deliverToSender };
}

function inventoryQuantity(inventory: readonly InventoryItem[], itemId: string): number {
  let total = 0;
  for (const item of inventory) {
    if (item.id === itemId) total += item.count;
  }
  return total;
}

function pickSmeltInput(
  candidates: readonly string[],
  inventory: readonly InventoryItem[],
  explicitCount: number | null,
): { itemId: string; count: number } {
  for (const candidate of candidates) {
    const owned = inventoryQuantity(inventory, candidate);
    if (owned > 0) {
      return {
        itemId: candidate,
        count: explicitCount ?? Math.max(1, Math.min(64, owned)),
      };
    }
  }
  return {
    itemId: candidates[0]!,
    count: explicitCount ?? 8,
  };
}

const GATHER_TARGETS: Record<string, { itemId: string; label: string; defaultCount: number }> = {
  原木: { itemId: "#minecraft:logs", label: "原木", defaultCount: 16 },
  木头: { itemId: "#minecraft:logs", label: "木头", defaultCount: 16 },
  树: { itemId: "#minecraft:logs", label: "原木", defaultCount: 16 },
  log: { itemId: "#minecraft:logs", label: "原木", defaultCount: 16 },
  logs: { itemId: "#minecraft:logs", label: "原木", defaultCount: 16 },
  wood: { itemId: "#minecraft:logs", label: "木头", defaultCount: 16 },
  圆石: { itemId: "minecraft:cobblestone", label: "圆石", defaultCount: 32 },
  石头: { itemId: "minecraft:cobblestone", label: "圆石", defaultCount: 32 },
  石料: { itemId: "minecraft:cobblestone", label: "圆石", defaultCount: 32 },
  cobblestone: { itemId: "minecraft:cobblestone", label: "圆石", defaultCount: 32 },
  stone: { itemId: "minecraft:cobblestone", label: "圆石", defaultCount: 32 },
  铁矿石: { itemId: "minecraft:raw_iron", label: "铁矿", defaultCount: 16 },
  铁矿: { itemId: "minecraft:raw_iron", label: "铁矿", defaultCount: 16 },
  原铁: { itemId: "minecraft:raw_iron", label: "粗铁", defaultCount: 16 },
  铁: { itemId: "minecraft:raw_iron", label: "铁矿", defaultCount: 16 },
  iron: { itemId: "minecraft:raw_iron", label: "铁矿", defaultCount: 16 },
  "iron ore": { itemId: "minecraft:raw_iron", label: "铁矿", defaultCount: 16 },
  煤矿石: { itemId: "minecraft:coal", label: "煤炭", defaultCount: 16 },
  煤矿: { itemId: "minecraft:coal", label: "煤炭", defaultCount: 16 },
  煤炭: { itemId: "minecraft:coal", label: "煤炭", defaultCount: 16 },
  煤: { itemId: "minecraft:coal", label: "煤炭", defaultCount: 16 },
  coal: { itemId: "minecraft:coal", label: "煤炭", defaultCount: 16 },
  铜矿石: { itemId: "minecraft:raw_copper", label: "铜矿", defaultCount: 16 },
  铜矿: { itemId: "minecraft:raw_copper", label: "铜矿", defaultCount: 16 },
  原铜: { itemId: "minecraft:raw_copper", label: "粗铜", defaultCount: 16 },
  铜: { itemId: "minecraft:raw_copper", label: "铜矿", defaultCount: 16 },
  copper: { itemId: "minecraft:raw_copper", label: "铜矿", defaultCount: 16 },
  "copper ore": { itemId: "minecraft:raw_copper", label: "铜矿", defaultCount: 16 },
  金矿石: { itemId: "minecraft:raw_gold", label: "金矿", defaultCount: 16 },
  金矿: { itemId: "minecraft:raw_gold", label: "金矿", defaultCount: 16 },
  原金: { itemId: "minecraft:raw_gold", label: "粗金", defaultCount: 16 },
  金: { itemId: "minecraft:raw_gold", label: "金矿", defaultCount: 16 },
  gold: { itemId: "minecraft:raw_gold", label: "金矿", defaultCount: 16 },
  "gold ore": { itemId: "minecraft:raw_gold", label: "金矿", defaultCount: 16 },
  钻石: { itemId: "minecraft:diamond", label: "钻石", defaultCount: 6 },
  diamond: { itemId: "minecraft:diamond", label: "钻石", defaultCount: 6 },
  沙子: { itemId: "minecraft:sand", label: "沙子", defaultCount: 32 },
  沙: { itemId: "minecraft:sand", label: "沙子", defaultCount: 32 },
  sand: { itemId: "minecraft:sand", label: "沙子", defaultCount: 32 },
  泥土: { itemId: "minecraft:dirt", label: "泥土", defaultCount: 32 },
  土: { itemId: "minecraft:dirt", label: "泥土", defaultCount: 32 },
  dirt: { itemId: "minecraft:dirt", label: "泥土", defaultCount: 32 },
  红石: { itemId: "minecraft:redstone", label: "红石", defaultCount: 16 },
  青金石: { itemId: "minecraft:lapis_lazuli", label: "青金石", defaultCount: 16 },
  绿宝石: { itemId: "minecraft:emerald", label: "绿宝石", defaultCount: 6 },
};

const CRAFT_TARGETS: Record<string, { itemId: string; label: string; defaultCount: number }> = {
  工作台: { itemId: "minecraft:crafting_table", label: "工作台", defaultCount: 1 },
  "crafting table": { itemId: "minecraft:crafting_table", label: "工作台", defaultCount: 1 },
  木镐: { itemId: "minecraft:wooden_pickaxe", label: "木镐", defaultCount: 1 },
  "wooden pickaxe": { itemId: "minecraft:wooden_pickaxe", label: "木镐", defaultCount: 1 },
  石镐: { itemId: "minecraft:stone_pickaxe", label: "石镐", defaultCount: 1 },
  "stone pickaxe": { itemId: "minecraft:stone_pickaxe", label: "石镐", defaultCount: 1 },
  铁镐: { itemId: "minecraft:iron_pickaxe", label: "铁镐", defaultCount: 1 },
  "iron pickaxe": { itemId: "minecraft:iron_pickaxe", label: "铁镐", defaultCount: 1 },
  金镐: { itemId: "minecraft:golden_pickaxe", label: "金镐", defaultCount: 1 },
  钻石镐: { itemId: "minecraft:diamond_pickaxe", label: "钻石镐", defaultCount: 1 },
  "diamond pickaxe": { itemId: "minecraft:diamond_pickaxe", label: "钻石镐", defaultCount: 1 },
  镐子: { itemId: "minecraft:pickaxe", label: "镐子", defaultCount: 1 },
  镐: { itemId: "minecraft:pickaxe", label: "镐子", defaultCount: 1 },
  pickaxe: { itemId: "minecraft:pickaxe", label: "镐子", defaultCount: 1 },
  木斧: { itemId: "minecraft:wooden_axe", label: "木斧", defaultCount: 1 },
  石斧: { itemId: "minecraft:stone_axe", label: "石斧", defaultCount: 1 },
  铁斧: { itemId: "minecraft:iron_axe", label: "铁斧", defaultCount: 1 },
  金斧: { itemId: "minecraft:golden_axe", label: "金斧", defaultCount: 1 },
  钻石斧: { itemId: "minecraft:diamond_axe", label: "钻石斧", defaultCount: 1 },
  斧子: { itemId: "minecraft:axe", label: "斧子", defaultCount: 1 },
  木铲: { itemId: "minecraft:wooden_shovel", label: "木铲", defaultCount: 1 },
  石铲: { itemId: "minecraft:stone_shovel", label: "石铲", defaultCount: 1 },
  铁铲: { itemId: "minecraft:iron_shovel", label: "铁铲", defaultCount: 1 },
  金铲: { itemId: "minecraft:golden_shovel", label: "金铲", defaultCount: 1 },
  钻石铲: { itemId: "minecraft:diamond_shovel", label: "钻石铲", defaultCount: 1 },
  铲子: { itemId: "minecraft:shovel", label: "铲子", defaultCount: 1 },
  木锄: { itemId: "minecraft:wooden_hoe", label: "木锄", defaultCount: 1 },
  石锄: { itemId: "minecraft:stone_hoe", label: "石锄", defaultCount: 1 },
  铁锄: { itemId: "minecraft:iron_hoe", label: "铁锄", defaultCount: 1 },
  金锄: { itemId: "minecraft:golden_hoe", label: "金锄", defaultCount: 1 },
  钻石锄: { itemId: "minecraft:diamond_hoe", label: "钻石锄", defaultCount: 1 },
  锄头: { itemId: "minecraft:hoe", label: "锄头", defaultCount: 1 },
  木剑: { itemId: "minecraft:wooden_sword", label: "木剑", defaultCount: 1 },
  石剑: { itemId: "minecraft:stone_sword", label: "石剑", defaultCount: 1 },
  铁剑: { itemId: "minecraft:iron_sword", label: "铁剑", defaultCount: 1 },
  金剑: { itemId: "minecraft:golden_sword", label: "金剑", defaultCount: 1 },
  钻石剑: { itemId: "minecraft:diamond_sword", label: "钻石剑", defaultCount: 1 },
  剑: { itemId: "minecraft:melee_weapon", label: "剑", defaultCount: 1 },
  熔炉: { itemId: "minecraft:furnace", label: "熔炉", defaultCount: 1 },
  furnace: { itemId: "minecraft:furnace", label: "熔炉", defaultCount: 1 },
  箱子: { itemId: "minecraft:chest", label: "箱子", defaultCount: 1 },
  chest: { itemId: "minecraft:chest", label: "箱子", defaultCount: 1 },
  火把: { itemId: "minecraft:torch", label: "火把", defaultCount: 4 },
  torch: { itemId: "minecraft:torch", label: "火把", defaultCount: 4 },
  木棍: { itemId: "minecraft:stick", label: "木棍", defaultCount: 4 },
  stick: { itemId: "minecraft:stick", label: "木棍", defaultCount: 4 },
  盾牌: { itemId: "minecraft:shield", label: "盾牌", defaultCount: 1 },
  shield: { itemId: "minecraft:shield", label: "盾牌", defaultCount: 1 },
  铁桶: { itemId: "minecraft:bucket", label: "铁桶", defaultCount: 1 },
  桶: { itemId: "minecraft:bucket", label: "铁桶", defaultCount: 1 },
  bucket: { itemId: "minecraft:bucket", label: "铁桶", defaultCount: 1 },
  床: { itemId: "minecraft:white_bed", label: "床", defaultCount: 1 },
  bed: { itemId: "minecraft:white_bed", label: "床", defaultCount: 1 },
  钓鱼竿: { itemId: "minecraft:fishing_rod", label: "钓鱼竿", defaultCount: 1 },
  鱼竿: { itemId: "minecraft:fishing_rod", label: "钓鱼竿", defaultCount: 1 },
  "fishing rod": { itemId: "minecraft:fishing_rod", label: "钓鱼竿", defaultCount: 1 },
  弓: { itemId: "minecraft:bow", label: "弓", defaultCount: 1 },
  bow: { itemId: "minecraft:bow", label: "弓", defaultCount: 1 },
  箭: { itemId: "minecraft:arrow", label: "箭", defaultCount: 4 },
  arrow: { itemId: "minecraft:arrow", label: "箭", defaultCount: 4 },
  剪刀: { itemId: "minecraft:shears", label: "剪刀", defaultCount: 1 },
  shears: { itemId: "minecraft:shears", label: "剪刀", defaultCount: 1 },
};

const SMELT_GROUPS: Record<string, { inputs: readonly string[]; label: string }> = {
  铁矿石: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  铁矿: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  原铁: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  铁锭: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  铁: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  iron: { inputs: ["minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"], label: "铁" },
  金矿石: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  金矿: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  原金: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  金锭: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  金: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  gold: { inputs: ["minecraft:raw_gold", "minecraft:gold_ore", "minecraft:deepslate_gold_ore"], label: "金" },
  铜矿石: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  铜矿: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  原铜: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  铜锭: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  铜: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  copper: { inputs: ["minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"], label: "铜" },
  沙子: { inputs: ["minecraft:sand", "minecraft:red_sand"], label: "玻璃" },
  玻璃: { inputs: ["minecraft:sand", "minecraft:red_sand"], label: "玻璃" },
  sand: { inputs: ["minecraft:sand", "minecraft:red_sand"], label: "玻璃" },
  glass: { inputs: ["minecraft:sand", "minecraft:red_sand"], label: "玻璃" },
  圆石: { inputs: ["minecraft:cobblestone"], label: "石头" },
  石头: { inputs: ["minecraft:cobblestone"], label: "石头" },
  cobblestone: { inputs: ["minecraft:cobblestone"], label: "石头" },
  stone: { inputs: ["minecraft:cobblestone"], label: "石头" },
  牛肉: { inputs: ["minecraft:beef"], label: "牛排" },
  牛排: { inputs: ["minecraft:beef"], label: "牛排" },
  beef: { inputs: ["minecraft:beef"], label: "牛排" },
  猪肉: { inputs: ["minecraft:porkchop"], label: "烤猪排" },
  猪排: { inputs: ["minecraft:porkchop"], label: "烤猪排" },
  pork: { inputs: ["minecraft:porkchop"], label: "烤猪排" },
  鸡肉: { inputs: ["minecraft:chicken"], label: "烤鸡肉" },
  熟鸡肉: { inputs: ["minecraft:chicken"], label: "烤鸡肉" },
  chicken: { inputs: ["minecraft:chicken"], label: "烤鸡肉" },
  土豆: { inputs: ["minecraft:potato"], label: "烤马铃薯" },
  马铃薯: { inputs: ["minecraft:potato"], label: "烤马铃薯" },
  potato: { inputs: ["minecraft:potato"], label: "烤马铃薯" },
};

const CROP_MAP: Record<string, string> = {
  小麦: "minecraft:wheat",
  胡萝卜: "minecraft:carrot",
  土豆: "minecraft:potato",
  马铃薯: "minecraft:potato",
  甜菜根: "minecraft:beetroot",
};

const DIRECTION_MAP: Record<string, "north" | "south" | "east" | "west"> = {
  北: "north",
  向北: "north",
  north: "north",
  南: "south",
  向南: "south",
  south: "south",
  东: "east",
  向东: "east",
  east: "east",
  西: "west",
  向西: "west",
  west: "west",
};

const ONE_INTERRUPT_CLAUSE = "(?:先|快)?(?:停下(?:来)?|停一?下|停止|别干了|别做了|别忙了|别挖了|别挖矿了|别砍了|别砍树了|别烧了|别炼了|别建了|别盖了|别打了|取消(?:当前)?任务|取消|算了|不用了|stop(?:\\s+(?:everything|working|mining|chopping|building|crafting|smelting|fighting|farming|fishing|that|it|now))?|cancel(?:\\s+(?:task|that|it))?)";

const INTERRUPT_AND_REPLACE = new RegExp(
  `^(?<interrupt>${ONE_INTERRUPT_CLAUSE}(?:(?:\\s*[，,;；、]\\s*|\\s+(?:and\\s+)?)${ONE_INTERRUPT_CLAUSE})*)(?:\\s*[，,;；、]\\s*|\\s+)(?:(?:改|换|转)(?:成|为)?|instead\\s*,?\\s*|and\\s+(?:then\\s+)?)?(?<next>.+)$`,
  "iu",
);

function validatedTask(
  rawSpec: Record<string, unknown>,
  replaceExisting: boolean,
  reply: string,
): ParsedChatCommand | null {
  const parsed = taskSpecSchema.safeParse(rawSpec);
  if (!parsed.success) return null;
  const spec = parsed.data;
  return {
    kind: "task",
    spec,
    replaceExisting,
    reply,
    requiredCapability: TASK_CAPABILITY[spec.kind] ?? "observe",
  };
}

export interface ParseChatCommandOptions {
  sender: string;
  addressed?: boolean;
  inventory?: readonly InventoryItem[];
}

export function parseChatCommand(rawBody: string, options: ParseChatCommandOptions): ParsedChatCommand | null {
  return parseClause(rawBody, options, true, false);
}

function parseClause(
  rawBody: string,
  options: ParseChatCommandOptions,
  allowCompound: boolean,
  inheritedReplace: boolean,
): ParsedChatCommand | null {
  const cleaned = cleanClause(rawBody);
  if (!cleaned) return options.addressed ? { kind: "ping" } : null;

  if (allowCompound) {
    const compound = INTERRUPT_AND_REPLACE.exec(cleaned);
    if (compound?.groups?.next) {
      const next = parseClause(compound.groups.next, options, false, true);
      if (next && next.kind !== "ping") return next;
    }
  }

  const { text, deliverToSender } = stripLeadingPolite(cleaned);
  const effective = cleanClause(text);
  if (!effective) return options.addressed ? { kind: "ping" } : null;

  if (/^(?:先|快)?(?:停下(?:来)?|停一?下|停止(?:行动|任务)?|别干了|别做了|别忙了|别挖了|别挖矿了|别砍了|别砍树了|别烧了|别炼了|别建了|别盖了|别打了|取消(?:当前)?(?:所有|全部)?(?:挖矿|砍树|熔炼|建造|任务)?|算了|stop(?:\s+(?:everything|all|working|mining|chopping|building|crafting|smelting|fighting|farming|fishing|now))?|cancel(?:\s+(?:all|task|tasks))?|halt)$/iu.test(effective)) {
    return { kind: "stop", replaceExisting: true };
  }

  if (/^(?:在吗|在不在|还在吗|你还在吗|你好|您好|嗨|哈喽|hi|hello|hey|状态|你在干嘛|在干嘛|帮(?:助|忙)|help|\?+|？+)$/iu.test(effective)) {
    return { kind: "ping" };
  }

  if (/^(?:先|快)?(?:回来|快回来|过来(?:一下)?|到我这(?:里|儿)?来?|回我身边|召回|传送过来|come\s+back|come\s+here|recall|summon)$/iu.test(effective)) {
    return { kind: "control", action: "recall", replaceExisting: true, reply: "好，我马上回来。" };
  }

  if (/^(?:先|快)?(?:跟着我|跟我来|跟我走|跟随(?:我)?|跟上(?:我)?|跟紧我|切换(?:为|成)?跟随(?:模式)?|跟随模式|follow(?:\s+me)?)$/iu.test(effective)) {
    return { kind: "control", action: "follow", replaceExisting: true, reply: "好，我跟着你。" };
  }

  if (/^(?:先|快)?(?:原地等待?(?:我|一下)?|等(?:我)?一下|在这(?:里)?等(?:我|一下)?|站在那(?:别动)?|站着别动|别动|待命|原地待命|stay(?:\s+here)?|wait(?:\s+here)?|hold(?:\s+position)?)$/iu.test(effective)) {
    return { kind: "control", action: "stay", replaceExisting: true, reply: "好，我原地待命。" };
  }

  const guardMatch = /^(?:(?:先|快|去)?(?:护卫|保护我|守护我|警戒|巡逻|放哨|切换(?:为|成)?(?:护卫|巡逻)(?:模式)?|(?:护卫|巡逻)模式|guard(?:\s+me)?|protect\s+me|patrol))(?:\s*(?<radius>\d{1,3})\s*(?:格|米|blocks?)?)?$/iu.exec(effective);
  if (guardMatch) {
    const radius = guardMatch.groups?.radius
      ? Math.max(2, Math.min(128, Number.parseInt(guardMatch.groups.radius, 10)))
      : 12;
    return validatedTask(
      { kind: "guard", player: options.sender, radius, requestedBy: options.sender, priority: 90 },
      true,
      `好，我进入护卫模式（范围 ${radius} 格）。`,
    );
  }

  const exploreMatch = /^(?:(?:先|快|去)?(?:自由行动|自由模式|自由探索|切换(?:为|成)?自由(?:模式|行动)?|四处逛逛|去探索|去探险|探索(?:一下)?(?:周围)?|explore|free(?:\s+roam)?))(?:\s*(?<dir>向?[东南西北]|north|south|east|west))?(?:\s*(?<radius>\d{1,4})\s*(?:格|米|blocks?)?)?$/iu.exec(effective);
  if (exploreMatch) {
    const rawDir = exploreMatch.groups?.dir?.toLowerCase();
    const direction = rawDir ? (DIRECTION_MAP[rawDir] ?? "any") : "any";
    const radius = exploreMatch.groups?.radius
      ? Math.max(8, Math.min(8192, Number.parseInt(exploreMatch.groups.radius, 10)))
      : 64;
    return validatedTask(
      { kind: "explore", radius, direction, requestedBy: options.sender },
      inheritedReplace,
      `好，我开始自由探索（半径 ${radius} 格）。`,
    );
  }

  if (/^(?:先|快|去)?(?:回家|回基地|回屋|回宿舍|go\s+home|return\s+home)$/iu.test(effective)) {
    return { kind: "go-home", replaceExisting: true };
  }

  const moveMatch = /^(?:(?:先|快)?(?:去|走到|移动到|前往|飞到|到|go\s+to|move\s+to|walk\s+to))\s*(?:坐标\s*)?(?<x>-?\d+(?:\.\d+)?)\s*[,，\s]\s*(?<y>-?\d+(?:\.\d+)?)\s*[,，\s]\s*(?<z>-?\d+(?:\.\d+)?)$/iu.exec(effective);
  if (moveMatch?.groups) {
    const x = Number.parseFloat(moveMatch.groups.x!);
    const y = Number.parseFloat(moveMatch.groups.y!);
    const z = Number.parseFloat(moveMatch.groups.z!);
    return validatedTask(
      { kind: "move", target: { x, y, z }, requestedBy: options.sender },
      inheritedReplace,
      `好，我前往 (${Math.round(x)}, ${Math.round(y)}, ${Math.round(z)})。`,
    );
  }

  if (/^(?:去|先)?(?:睡觉|睡一觉|找床睡(?:觉)?|go\s+to\s+sleep|sleep)$/iu.test(effective)) {
    return validatedTask(
      { kind: "sleep", radius: 32, requestedBy: options.sender },
      inheritedReplace,
      "好，我去找床睡觉。",
    );
  }

  const fishMatch = /^(?:去|先)?(?:钓鱼|钓点鱼|垂钓|go\s+fishing|fish)(?:\s*(?<count>\d{1,3}|[一二两三四五六七八九十百]+)\s*(?:次|条)?)?$/iu.exec(effective);
  if (fishMatch) {
    const count = parseSmallCount(fishMatch.groups?.count, undefined, 8, 256);
    return validatedTask(
      { kind: "fish", count, radius: 24, requestedBy: options.sender },
      inheritedReplace,
      `好，我去钓鱼（${count} 次）。`,
    );
  }

  if (/^(?:去|先)?(?:整理(?:一下)?(?:仓库|箱子)|收拾(?:一下)?箱子|organize\s+storage)$/iu.test(effective)) {
    return validatedTask(
      { kind: "organize-storage", radius: 24, requestedBy: options.sender },
      inheritedReplace,
      "好，我去整理箱子。",
    );
  }

  if (/^(?:去|先)?(?:存(?:一下)?(?:东西|物品|背包)|把东西存(?:进|入)箱子|放回箱子|store(?:\s+items)?)$/iu.test(effective)) {
    return validatedTask(
      { kind: "store", requestedBy: options.sender },
      inheritedReplace,
      "好，我把身上的东西存进箱子。",
    );
  }

  if (/^(?:去|先)?(?:打怪|清怪|消灭怪物|清理怪物|战斗|fight(?:\s+hostiles?)?|clear\s+mobs)$/iu.test(effective)) {
    return validatedTask(
      { kind: "combat", targetType: "hostile", maxDistance: 24, requestedBy: options.sender },
      inheritedReplace,
      "好，我去清理周围的怪物。",
    );
  }

  if (/^(?:去|先)?(?:备粮|找食物|找点吃的|弄点吃的|准备食物|get\s+food)$/iu.test(effective)) {
    return validatedTask(
      { kind: "provision-food", count: 8, requestedBy: options.sender },
      inheritedReplace,
      "好，我去准备 8 份食物。",
    );
  }

  const farmMatch = /^(?:去|先)?(?:(?:种地|种田|收菜|收割(?:农田|作物)?|播种|照料农田|打理农田)|(?<verb>种|播种|种植|收割|照料|打理)\s*(?:一下|点|一些)?\s*(?<crop>小麦|胡萝卜|土豆|马铃薯|甜菜根)(?:\s*(?:田|农田|作物))?)$/iu.exec(effective);
  if (farmMatch) {
    const verb = farmMatch.groups?.verb ?? effective;
    const action = /收割|收菜/u.test(verb) ? "harvest" : /种|播/u.test(verb) ? "plant" : "cycle";
    const cropId = farmMatch.groups?.crop ? (CROP_MAP[farmMatch.groups.crop] ?? "minecraft:wheat") : "minecraft:wheat";
    return validatedTask(
      { kind: "farm", cropId, action, radius: 16, requestedBy: options.sender },
      inheritedReplace,
      `好，我去打理农田（${cropId}）。`,
    );
  }

  // Smelting: check explicit resource id first, then common Chinese/English smelting targets.
  const smeltExplicit = /^(?:去|先)?(?:烧炼|熔炼|烧|炼|smelt)\s+(?<itemId>[a-z0-9_.-]+:[a-z0-9/._-]+)(?:\s*(?<count>\d{1,4}))?$/iu.exec(effective);
  if (smeltExplicit?.groups?.itemId) {
    const count = parseSmallCount(smeltExplicit.groups.count, undefined, 8, 4096);
    const itemId = smeltExplicit.groups.itemId.toLowerCase();
    return validatedTask(
      { kind: "smelt", itemId, count, requestedBy: options.sender },
      inheritedReplace,
      `好，我去熔炼 ${itemId} ×${count}。`,
    );
  }

  const smeltNamed = /^(?:去|先)?(?:(?:烧炼|熔炼|烧|炼|烤)\s*(?:一点|一些|点|些)?\s*(?<count>半组|\d{1,4}|[一二两三四五六七八九十百]+)?\s*(?<unit>组|个|块|份)?\s*(?<target>铁矿石|铁矿|原铁|铁锭|铁|金矿石|金矿|原金|金锭|金|铜矿石|铜矿|原铜|铜锭|铜|沙子|玻璃|圆石|石头|牛肉|牛排|猪肉|猪排|鸡肉|熟鸡肉|土豆|马铃薯)|smelt\s+(?<enCount>\d{1,4})?\s*(?<enTarget>iron|gold|copper|sand|glass|cobblestone|stone|beef|pork|chicken|potato))$/iu.exec(effective);
  if (smeltNamed?.groups) {
    const targetKey = (smeltNamed.groups.target ?? smeltNamed.groups.enTarget ?? "").toLowerCase();
    const group = SMELT_GROUPS[targetKey];
    if (group) {
      const explicitRaw = smeltNamed.groups.count ?? smeltNamed.groups.enCount;
      const explicitCount = explicitRaw
        ? parseSmallCount(explicitRaw, smeltNamed.groups.unit, 8, 4096)
        : smeltNamed.groups.unit === "组"
          ? 64
          : null;
      const picked = pickSmeltInput(group.inputs, options.inventory ?? [], explicitCount);
      return validatedTask(
        { kind: "smelt", itemId: picked.itemId, count: picked.count, requestedBy: options.sender },
        inheritedReplace,
        `好，我去熔炼${group.label}（${picked.itemId} ×${picked.count}）。`,
      );
    }
  }

  // Crafting: explicit id or named recipe.
  const craftExplicit = /^(?:去|先)?(?:合成|制作|打造|搓|craft)\s*(?:(?<count>半组|\d{1,4}|[一二两三四五六七八九十百]+)\s*(?<unit>组|个|把|件|张)?)?\s*(?<itemId>[a-z0-9_.-]+:[a-z0-9/._-]+)$/iu.exec(effective);
  if (craftExplicit?.groups?.itemId) {
    const count = parseSmallCount(craftExplicit.groups.count, craftExplicit.groups.unit, 1, 4096);
    const itemId = craftExplicit.groups.itemId.toLowerCase();
    return validatedTask(
      {
        kind: "craft",
        itemId,
        count,
        ...(deliverToSender ? { deliverTo: options.sender } : {}),
        requestedBy: options.sender,
      },
      inheritedReplace,
      `好，我去制作 ${itemId} ×${count}。`,
    );
  }

  const craftNamed = /^(?:去|先)?(?:(?:合成|制作|做|打造|搓|craft)\s*(?:一点|一些|点|些)?\s*(?<count>半组|\d{1,4}|[一二两三四五六七八九十百]+)?\s*(?<unit>组|个|把|件|张)?\s*(?<target>工作台|木镐|石镐|铁镐|金镐|钻石镐|镐子|镐|木斧|石斧|铁斧|金斧|钻石斧|斧子|木铲|石铲|铁铲|金铲|钻石铲|铲子|木锄|石锄|铁锄|金锄|钻石锄|锄头|木剑|石剑|铁剑|金剑|钻石剑|剑|熔炉|箱子|火把|木棍|盾牌|铁桶|桶|床|钓鱼竿|鱼竿|弓|箭|剪刀|crafting\s*table|wooden\s*pickaxe|stone\s*pickaxe|iron\s*pickaxe|diamond\s*pickaxe|pickaxe|furnace|chest|torch|stick|shield|bucket|bed|fishing\s*rod|bow|arrow|shears))$/iu.exec(effective);
  if (craftNamed?.groups?.target) {
    const targetKey = craftNamed.groups.target.toLowerCase().replace(/\s+/gu, " ");
    const entry = CRAFT_TARGETS[targetKey];
    if (entry) {
      const count = parseSmallCount(craftNamed.groups.count, craftNamed.groups.unit, entry.defaultCount, 4096);
      return validatedTask(
        {
          kind: "craft",
          itemId: entry.itemId,
          count,
          ...(deliverToSender ? { deliverTo: options.sender } : {}),
          requestedBy: options.sender,
        },
        inheritedReplace,
        `好，我去制作${entry.label} ×${count}。`,
      );
    }
  }

  // Gathering: generic mine/chop first, then explicit id or named material.
  if (/^(?:去|先)?(?:挖挖矿|挖点矿|挖矿|下矿|采矿|mine|go\s+mining)$/iu.test(effective)) {
    return validatedTask(
      { kind: "gather", itemId: "minecraft:raw_iron", count: 16, requestedBy: options.sender },
      inheritedReplace,
      "好，我去挖矿（目标 minecraft:raw_iron ×16）。",
    );
  }

  if (/^(?:去|先)?(?:砍砍树|砍点树|砍树|砍木头|砍点木头|伐木|收集原木|chop\s+trees?|chop\s+wood|cut\s+trees?)$/iu.test(effective)) {
    return validatedTask(
      { kind: "gather", itemId: "#minecraft:logs", count: 16, requestedBy: options.sender },
      inheritedReplace,
      "好，我去砍树收集原木（#minecraft:logs ×16）。",
    );
  }

  const gatherExplicit = /^(?:去|先)?(?:采集|收集|挖|砍|gather|collect|mine)\s*(?:(?<count>半组|\d{1,5}|[一二两三四五六七八九十百]+)\s*(?<unit>组|个|块|根)?)?\s*(?<itemId>#?[a-z0-9_.-]+:[a-z0-9/._-]+)$/iu.exec(effective);
  if (gatherExplicit?.groups?.itemId) {
    const count = parseSmallCount(gatherExplicit.groups.count, gatherExplicit.groups.unit, 16, MAX_ITEM_COUNT);
    const itemId = gatherExplicit.groups.itemId.toLowerCase();
    return validatedTask(
      { kind: "gather", itemId, count, requestedBy: options.sender },
      inheritedReplace,
      `好，我去采集 ${itemId} ×${count}。`,
    );
  }

  const gatherNamed = /^(?:去|先)?(?:采集|收集|挖|砍|弄|找|采|gather|collect|mine)\s*(?:一点|一些|点|些)?\s*(?<count>半组|\d{1,5}|[一二两三四五六七八九十百]+)?\s*(?<unit>组|个|块|根|份)?\s*(?<target>原木|木头|树|圆石|石头|石料|铁矿石|铁矿|原铁|铁|煤矿石|煤矿|煤炭|煤|铜矿石|铜矿|原铜|铜|金矿石|金矿|原金|金|钻石|沙子|沙|泥土|土|红石|青金石|绿宝石|logs?|wood|cobblestone|stone|iron(?:\s+ore)?|coal|copper(?:\s+ore)?|gold(?:\s+ore)?|diamond|sand|dirt)$/iu.exec(effective);
  if (gatherNamed?.groups?.target) {
    const targetKey = gatherNamed.groups.target.toLowerCase().replace(/\s+/gu, " ");
    const entry = GATHER_TARGETS[targetKey];
    if (entry) {
      const count = parseSmallCount(gatherNamed.groups.count, gatherNamed.groups.unit, entry.defaultCount, MAX_ITEM_COUNT);
      return validatedTask(
        { kind: "gather", itemId: entry.itemId, count, requestedBy: options.sender },
        inheritedReplace,
        `好，我去采集${entry.label} ×${count}。`,
      );
    }
  }

  return null;
}

export interface ChatCommandRouterOptions {
  service: ControlService;
  settings: () => ChatControlSettings;
  linkStatus: () => ChatLinkStatus;
}

function ownerDistanceOf(companion: Companion | null): number | null {
  if (!companion) return null;
  const snap = companion.snapshot;
  if (typeof snap.ownerDistance === "number" && Number.isFinite(snap.ownerDistance)) {
    return snap.ownerDistance;
  }
  if (snap.ownerPosition) {
    return Math.hypot(
      snap.position.x - snap.ownerPosition.x,
      snap.position.y - snap.ownerPosition.y,
      snap.position.z - snap.ownerPosition.z,
    );
  }
  return null;
}

function offlinePingReply(companion: Companion, linkStatus: ChatLinkStatus): string {
  const activeId = companion.activeTaskId;
  const stanceLabel = { follow: "跟随", stay: "原地等待", guard: "护卫", work: "干活" }[companion.snapshot.stance ?? "follow"] ?? "待命";
  const statusText = activeId ? `当前正在执行任务` : `当前${stanceLabel}`;
  if (linkStatus.mode === "local-only") {
    return `我在，${statusText}。AI 聊天未接通，可直接说：挖矿、砍树、炼铁、跟我来、原地等、巡逻、先回来、回家。`;
  }
  return `我在，${statusText}。`;
}

export class ChatCommandRouter {
  readonly #service: ControlService;
  readonly #settings: () => ChatControlSettings;
  readonly #linkStatus: () => ChatLinkStatus;
  #mutationChain: Promise<void> = Promise.resolve();
  readonly #pendingSpeeches = new Set<Promise<void>>();

  constructor(options: ChatCommandRouterOptions) {
    this.#service = options.service;
    this.#settings = options.settings;
    this.#linkStatus = options.linkStatus;
  }

  /**
   * Synchronously classifies an incoming chat message and returns metadata for
   * the InboxItem plus a deferred execution callback when handled locally.
   */
  prepare(input: IncomingChatInput): IncomingChatDecision {
    if (!input.fromOwner) {
      return { metadata: { addressed: false, triggered: false, handledLocally: false } };
    }

    const companion = this.#service.companion();
    if (!companion?.connected || companion.id !== input.companionId) {
      return { metadata: { addressed: false, triggered: false, handledLocally: false } };
    }

    const settings = this.#settings();
    const linkStatus = this.#linkStatus();
    const profile = this.#service.getProfile();
    const names = [
      ...(this.#service.profile.needsSetup() ? [] : [profile.name]),
      companion.name,
    ];

    const trigger = matchChatTrigger(input.text, settings, names, ownerDistanceOf(companion));
    if (!trigger.triggered) {
      return { metadata: { addressed: trigger.addressed, triggered: false, handledLocally: false } };
    }

    const localActive = settings.localCommands === "always"
      || (settings.localCommands === "offline-only" && !linkStatus.aiConnected);
    if (!localActive) {
      return { metadata: { addressed: trigger.addressed, triggered: true, handledLocally: false } };
    }

    const parsed = parseChatCommand(trigger.body, {
      sender: input.from || companion.ownerName || "player",
      addressed: trigger.addressed,
      inventory: companion.snapshot.inventory,
    });
    if (!parsed) {
      if (!linkStatus.aiConnected && trigger.addressed) {
        const expectedCompanionId = companion.id;
        return {
          metadata: {
            addressed: trigger.addressed,
            triggered: true,
            handledLocally: true,
            localAction: "offline-hint",
          },
          run: () => {
            this.#speakInBackground(
              "收到了，但 AI 聊天未接通（未开唤醒也无事件轮询），复杂需求暂时无法处理。目前可用本地指令：挖矿/砍树/炼铁/合成/去坐标/跟随/待命/护卫/回家/停下。",
              expectedCompanionId,
            );
          },
        };
      }
      return { metadata: { addressed: trigger.addressed, triggered: true, handledLocally: false } };
    }

    if (parsed.kind === "ping") {
      if (linkStatus.aiConnected) {
        return { metadata: { addressed: trigger.addressed, triggered: true, handledLocally: false } };
      }
      const reply = offlinePingReply(companion, linkStatus);
      const expectedCompanionId = companion.id;
      return {
        metadata: {
          addressed: trigger.addressed,
          triggered: true,
          handledLocally: true,
          localAction: "status-ping",
        },
        run: () => {
          this.#speakInBackground(reply, expectedCompanionId);
        },
      };
    }

    if (parsed.kind === "task") {
      const supported = companion.capabilities.includes(parsed.requiredCapability);
      if (!supported && linkStatus.aiConnected) {
        return { metadata: { addressed: trigger.addressed, triggered: true, handledLocally: false } };
      }
    }

    const localAction = parsed.kind === "task"
      ? `task:${parsed.spec.kind}`
      : parsed.kind === "control"
        ? `control:${parsed.action}`
        : parsed.kind;
    const expectedCompanionId = companion.id;

    return {
      metadata: {
        addressed: trigger.addressed,
        triggered: true,
        handledLocally: true,
        localAction,
      },
      run: () => {
        void this.#enqueueMutation(async () => {
          const reply = await this.#execute(parsed, expectedCompanionId);
          if (reply) this.#speakInBackground(reply, expectedCompanionId);
        });
      },
    };
  }

  async whenIdle(): Promise<void> {
    await this.#mutationChain;
    await Promise.allSettled([...this.#pendingSpeeches]);
  }

  #enqueueMutation(work: () => Promise<void>): Promise<void> {
    const run = this.#mutationChain.then(work, work);
    this.#mutationChain = run.then(() => undefined, () => undefined);
    return run;
  }

  #speakInBackground(message: string, expectedCompanionId: string): void {
    const current = this.#service.companion();
    if (!current?.connected || current.id !== expectedCompanionId) return;
    const pending = this.#service.say(message, "chat-command")
      .catch(() => undefined)
      .finally(() => {
        this.#pendingSpeeches.delete(pending);
      });
    this.#pendingSpeeches.add(pending);
  }

  async #execute(
    command: Exclude<ParsedChatCommand, { kind: "ping" }>,
    expectedCompanionId: string,
  ): Promise<string | null> {
    const current = this.#service.companion();
    if (!current?.connected || current.id !== expectedCompanionId) return null;
    try {
      switch (command.kind) {
        case "stop": {
          const cancelled = this.#service.cancelAllTasks("玩家在聊天中要求停下");
          try {
            await this.#service.controlCompanion("stay");
          } catch {
            // Backends without control still cancel all tasks cleanly.
          }
          return cancelled.length > 0 ? "好，已停止当前任务并原地待命。" : "好，我原地停下待命。";
        }
        case "control": {
          let cancelledCount = 0;
          if (command.replaceExisting) {
            cancelledCount = this.#service.cancelAllTasks(`玩家在聊天中切换为 ${command.action}`).length;
          }
          await this.#service.controlCompanion(command.action);
          return cancelledCount > 0 ? `已取消原任务，${command.reply}` : command.reply;
        }
        case "go-home": {
          const snapshot = this.#service.snapshot();
          const home = snapshot.homeState;
          const cancelledCount = this.#service.cancelAllTasks("玩家在聊天中要求回家").length;
          const prefix = cancelledCount > 0 ? "已取消原任务，" : "";
          if (!home) {
            try {
              await this.#service.controlCompanion("recall");
              return `${prefix}目前还没有记录家的位置，我先回到你身边。`;
            } catch {
              return `${prefix}目前还没有记录家的位置，无法自动回家。`;
            }
          }
          this.#service.assignTask({
            kind: "move",
            target: home.position,
            dimension: home.dimension,
            requestedBy: current.ownerName ?? "player",
          }, "chat-command");
          return `${prefix}好，我回家（${Math.round(home.position.x)}, ${Math.round(home.position.y)}, ${Math.round(home.position.z)}）。`;
        }
        case "task": {
          let cancelledCount = 0;
          if (command.replaceExisting) {
            cancelledCount = this.#service.cancelAllTasks("玩家在聊天中更换了任务").length;
          }
          this.#service.assignTask(command.spec, "chat-command");
          return cancelledCount > 0 ? `已取消原任务，${command.reply}` : command.reply;
        }
      }
    } catch (caught) {
      const reason = caught instanceof Error ? caught.message : String(caught);
      return `没法执行这个指令：${reason.slice(0, 120)}`;
    }
  }
}
