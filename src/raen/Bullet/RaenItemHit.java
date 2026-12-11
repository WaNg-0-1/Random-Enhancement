package raen.Bullet;

import arc.Core;
import arc.graphics.Color;
import arc.math.Angles;
import arc.math.Mathf;
import arc.struct.ObjectIntMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.content.Fx;
import mindustry.content.Items;
import mindustry.content.StatusEffects;
import mindustry.entities.Fires;
import mindustry.entities.Lightning;
import mindustry.entities.Units;
import mindustry.entities.bullet.BulletType;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Bullet;
import mindustry.gen.Groups;
import mindustry.gen.Healthc;
import mindustry.gen.Unit;
import raen.Enemy.StatusEffectCore.KineticBulletType;
import mindustry.type.StatusEffect;
import mindustry.world.Tile;
import mindustry.Vars;
import raen.Bullet.effect.RaenEffectJY;
import raen.Bullet.effect.RaenEffectLY;
import raen.Bullet.effect.RaenEffectLS;
import raen.Bullet.effect.RaenEffectZJ;
import raen.Bullet.effect.RaenEffectZM;

/**
 * 物品标签命中处理器。
 * <p>
 * {@link RaenApplyBlock} 把物品标签写到子弹上时，同时写下 {@link #ID} 这个「总开关」标签，
 * 于是子弹命中时本处理器会被 {@link RaenEffectBase} 的事件分发唤醒，按子弹身上的物品标签结算：
 * <p>
 * <b>四属性</b>（爆炸 B / 燃烧 C / 放射 F / 放电 D）<b>独立于主标签与物品标签</b>，分两种结算方式：
 * <ul>
 *   <li><b>爆炸 B</b>（命中时抽签）：抽中「范围伤害」的子弹在命中处炸，抽中「聚爆」的则给目标叠 1 层；</li>
 *   <li><b>燃烧 C</b>（挂标签时）：每满 200% 给经过的子弹挂「燎原」标签，<b>不再有命中点燃</b>；</li>
 *   <li><b>放射性 F</b>（挂标签时）：方块按 F 的概率给经过的子弹挂「中毒」标签，命中照常叠中毒层；</li>
 *   <li><b>放电性 D</b>（挂标签时）：方块按 1.25×D 的概率给经过的子弹挂「电荷」标签，
 *       电荷按这发子弹的<b>全伤害</b>结算。</li>
 * </ul>
 * 所以只要方块里的物品能提供某一种属性，哪怕这发子弹因为名额限制一个物品标签都没挂上，
 * 也照样会判定该属性。概率超过 100% 时按 100% 处理。
 * <p>
 * <b>物品行为</b>：铜/钛/钍/铍/钨/碳化物的加伤在「获得标签时」一次性结算（见
 * {@link RaenApplyBlock}），其余物品在这里按命中结算；硅的追踪由 {@link #onTick(float)} 每帧转向。
 * <p>
 * 铅 / 煤 / 孢子夹 / 废料的层数记在<b>目标</b>身上（同一目标被连续命中才会叠起来），
 * 目标死亡或世界重置时自动清空。
 */
public class RaenItemHit extends RaenEffectBase {

    /** 子弹标签名：唯一，定下后不要改 */
    public static final String ID = "raenItem";
    public static final RaenItemHit INSTANCE;

    /**
     * 四属性载体标签：方块把「装载物品的四属性合计」写在这两个标签上（层数 = 属性值 × 100）。
     * <p>
     * 只有<b>爆炸（B）</b>需要带到命中时结算；
     * 燃烧（C）与放电（D）、放射（F）都在<b>挂标签时</b>直接判定并转成对应的标签
     * （C→燎原，D→电荷，F→中毒，见 {@code RaenApplyBlock#rollAttributeTags}），所以不用写成属性标签。
     */
    public static final String ATTR_B = "raenAttrB";   // 爆炸性
    /** 放电性（只用于「命中生成能量点」，层数 = D×100） */
    public static final String ATTR_D = "raenAttrD";
    // 燃烧性不再有「命中时」效果：它只在挂标签时转成「燎原」标签（记在 raenlyC 上），
    // 所以不需要 ATTR_C 这个子弹属性载体（旧的 ATTR_C 标签已无人读取）
    /** 属性值 → 标签层数的放大倍数（0.15 → 15） */
    public static final float ATTR_SCALE = 100f;

    /**
     * 爆炸性在「子弹经过领域」时抽的那一次签：抽中「范围伤害」→ 打上本标签，
     * 之后这发子弹<b>每次命中都会炸</b>（{@link #onHit()} 只看这个标签，不再按 B 掷骰）。
     */
    public static final String BURST_BOOM = "raenBurstBoom";
    /**
     * 「这发子弹已经为爆炸性抽过签」的标记：一发子弹只抽一次，
     * 避免穿过第二个爆炸领域时又抽出一个「既带聚爆又爆炸」的组合。
     */
    public static final String BURST_DRAWN = "raenBurstDrawn";

    /** 追踪载体标签：层数 = 搜索半径（格）。硅 = 24，玻璃碎片 = 12 */
    public static final String HOMING = "raenHoming";

    /** 铅的延迟子弹标记：层数 = 触发范围伤害的半径（格），命中时结算一次 */
    public static final String LEAD_SHARD = "raenLeadShard";

    static {
        INSTANCE = new RaenItemHit();
        register(INSTANCE);          // ★ 必须，注册进全局分发
    }

    // ==================== 四属性调参 ====================
    /** 爆炸：每 1 点爆炸性提供的半径（格） */
    public float explodeRadiusPerPoint = 3.6f;
    /** 爆炸：每 1 点爆炸性提供的固定伤害 */
    public float explodeFlatPerPoint = 1f;
    /** 爆炸：每 1 点爆炸性换算成子弹伤害的百分比（0.01 = 1%，即 B=2.2 → 2.2% 子弹伤害） */
    public float explodePercentPerPoint = 0.01f;
    /** 放电性 → 给经过的子弹挂「电荷」标签的概率倍率（方块挂标签时用） */
    public float chargeTagChance = 1.25f;
    /** 放射性 → 给经过的子弹挂「中毒」标签的概率倍率（方块挂标签时用） */
    public float poisonTagChance = 1f;
    /**
     * 爆炸性触发时的二选一权重：落到「聚爆」的比例，剩下的走「范围伤害」。
     * 0.5 = 各一半（需求就是“概率相同”）。
     */
    public float burstTagShare = 0.5f;
    /** 放电性 → 命中生成能量点的概率除数：概率 = D ÷ 该值（5 → D=100% 时 20%） */
    public float energyNodeChanceDivisor = 5f;
    /**
     * 能量点生成半径在「目标碰撞体积」之外额外加的格数。
     * 2 格太挤（同一目标被打几轮后节点会糊成一团），放宽到 6 格让它们铺得开一些。
     */
    public float energyNodeRadiusTiles = 6f;

    // ==================== 物品行为调参 ====================
    /** 钍：穿甲比例（额外造成 敌方护甲值 × 该比例 的伤害，等效无视这么多护甲） */
    public float thoriumArmorPierce = 0.3f;

    /** 碳化物：额外伤害 = 敌方护甲 × 该比例（0.75 = 75%） */
    public float carbideArmorRatio = 0.75f;
    /** 碳化物：动能导弹数量区间（每次命中 1 枚） */
    public int carbideMissileMin = 1, carbideMissileMax = 1;
    /** 碳化物：导弹生成圆环的半径区间（格，以命中目标为中心） */
    public float carbideRingMinTiles = 15f, carbideRingMaxTiles = 25f;
    /** 碳化物：单枚导弹的伤害 = 子弹伤害 × 该比例区间（1%~9%） */
    public float carbideMissileDamageMin = 0.01f, carbideMissileDamageMax = 0.09f;
    /** 碳化物：导弹伤害倍率区间（1~2.5 倍） */
    public float carbideMissileMinMultiplier = 1f, carbideMissileMaxMultiplier = 2.5f;
    /** 碳化物：导弹射程 / 追踪半径（格） */
    public float carbideMissileRangeTiles = 35f, carbideMissileHomingTiles = 35f;
    /** 碳化物：导弹初速 / 寿命（tick）/ drag（必须为负，越负越偏后期爆发） */
    public float carbideMissileSpeed = 1f, carbideMissileLifetime = 120f, carbideMissileDrag = -0.006f;

    /** 钛 / 钨：击退量 = 子弹伤害 × 该比例（直接作为冲量，即速度增量） */
    public float knockbackDamageRatio = 0.1f;

    /** 石墨：麻痹半径（格） */
    public float graphiteRadiusTiles = 5f;
    /** 石墨：麻痹时间（秒） */
    public float graphiteSeconds = 3f;
    /** 石墨：额外固定伤害 */
    public float graphiteFlatDamage = 3f;

    /** 塑钢：碎片数量下限 / 上限 */
    public int plastaniumMin = 1, plastaniumMax = 4;
    /** 塑钢：碎片伤害占子弹伤害的比例 */
    public float plastaniumDamageMin = 0.025f, plastaniumDamageMax = 0.075f;
    /** 塑钢：碎片生成圆环的半径范围（格，以命中点为圆心） */
    public float plastaniumRingMin = 3f, plastaniumRingMax = 7f;
    /** 塑钢：碎片从圆环上飞到「越过圆心」所需的时间（tick） */
    public float plastaniumTravelTicks = 40f;
    /**
     * 塑钢：每颗碎片的<b>随机生成延迟</b>上限（tick，0 = 不延迟）。
     * <p>
     * 一次命中产多颗碎片时，如果全部同帧生成，命中同一个目标就会同一帧结算好几次；
     * 加了 0~{@code 30} tick 的随机延迟后，碎片会错峰飞出、错峰命中，既降低瞬时峰值，
     * 视觉上也不会「一下子扎堆炸开」。
     */
    public float plastaniumDelayTicks = 30f;

    /** 布：有盾目标的额外伤害比例（12.5%） */
    public float phaseShieldBonus = 0.125f;
    /** 布：附带敌方护盾值比例（1.5%） */
    public float phaseShieldRatio = 0.015f;
    /** 布：附带伤害封顶（× 子弹伤害；175%） */
    public float phaseShieldCap = 1.75f;
    /** 布：对盾目标额外附加的真实伤害比例（1% 子弹伤害） */
    public float phaseShieldTrueRatio = 0.01f;

    /** 布：每层「临时盾」提供的生成概率（0.5%） */
    public float phaseShieldChancePerStack = 0.005f;
    /** 布：临时盾半径 = 该值 + 层数 × {@link #phaseShieldRadiusPerStack}（格） */
    public float phaseShieldRadiusBase = 4f;
    public float phaseShieldRadiusPerStack = 1f / 16f;
    /** 布：临时盾时长 = 该值 + 层数 × {@link #phaseShieldSecondsPerStack}（秒） */
    public float phaseShieldSecondsBase = 4f;
    public float phaseShieldSecondsPerStack = 1f / 40f;
    /** 布：临时盾固定血量（不受子弹伤害影响的部分） */
    public float phaseShieldHpFlat = 360f;
    /** 布：临时盾血量 = 固定值 + 子弹伤害 × (该值 + 层数 × {@link #phaseShieldHpPerStack})（150% + 3%/层） */
    public float phaseShieldHpBase = 1.5f;
    public float phaseShieldHpPerStack = 0.03f;

    /** 合金：闪电条数 */
    public int surgeMin = 1, surgeMax = 4;
    /** 合金：闪电长度的硬上限（格）—— 无论怎么配都不会超过 16 */
    public static final float SURGE_MAX_TILES = 16f;
    /** 合金：闪电长度（格），会被 {@link #SURGE_MAX_TILES} 夹住 */
    public float surgeLengthMin = 4f, surgeLengthMax = 16f;
    /** 合金：闪电伤害比例 */
    public float surgeDamageMin = 0.025f, surgeDamageMax = 0.075f;
    /** 合金：连锁层数概率 —— 1 层 66%，2 层 33%，其余（1%）3 层 */
    public float surgeChainOneChance = 0.66f, surgeChainTwoChance = 0.33f;
    /** 石墨：麻痹命中特效颜色 */
    public Color surgeColor = Color.valueOf("C9E8FF");
    /** 合金：闪电颜色（与合金标签配色一致） */
    public Color surgeLightningColor = Color.valueOf("F3E979");
    /** 布：命中特效颜色 */
    public Color phaseColor = Color.valueOf("F0D8A8");

    /** 爆混：范围伤害半径（格）与比例 */
    public float blastRadiusTiles = 3.6f;
    public float blastDamageRatio = 0.01f;
    /** 爆混：爆炸状态持续时间（秒） */
    public float blastSeconds = 3f;
    /** 氧化物：腐蚀半径（格）与时间（秒） */
    public float oxideRadiusTiles = 3.6f;
    public float oxideSeconds = 3f;
    /** 硫：燃烧时间（秒） */
    public float burnSeconds = 5f;
    /** 孢子夹：孢子减速时间（秒） */
    public float sporeSeconds = 5f;
    /** 孢子夹：叠层上限 */
    public int sporeMaxStacks = 100;
    /** 孢子夹：每层提供多少概率触发削弱（每层 1%） */
    public float sporeChancePerStack = 0.01f;
    /** 孢子夹：削弱的基础时长（秒） */
    public float sporeSapBaseSeconds = 5f;
    /** 孢子夹：削弱每层追加的时长（秒） */
    public float sporeSapPerStackSeconds = 0.1f;
    /** 沙子：泥泞时间（秒） */
    public float mudSeconds = 3f;
    /** 沙子：叠层上限 */
    public int sandMaxStacks = 100;
    /** 沙子：每层提供的「生成临时墙」概率（每层 1%） */
    public float sandChancePerStack = 0.0125f;
    /** 沙子：临时墙生命 = 基础 + 层数 × 每层 */
    public float wallBaseHealth = 50f;
    public float wallHealthPerStack = 1f;
    /** 沙子：临时墙存在时间 = 基础 + 层数 × 每层（秒） */
    public float wallBaseSeconds = 5f;
    public float wallSecondsPerStack = 0.1f;

    /** 铅：范围伤害半径 = 基础 + 每层追加（格） */
    public float leadRadiusBaseTiles = 3f;
    public float leadRadiusPerStack = 0.1f;
    /** 铅：单层触发概率（每层 1%） */
    public float leadChancePerStack = 0.01f;
    /** 铅：层数上限（概率封顶用） */
    public int leadMaxStacks = 100;
    /** 煤：单层触发概率（每层 5%） */
    public float coalChancePerStack = 0.05f;
    /** 煤：层数上限 */
    public int coalMaxStacks = 100;
    /** 废料：层数上限 */
    public int scrapMaxStacks = 5;
    /** 废料：每层结算间隔（秒）与该次静止时间（秒） */
    public float scrapIntervalSeconds = 5f;
    public float scrapFreezeSeconds = 1f;

    /** 硅：追踪转向速度（度/帧） */
    public float homingTurnDegrees = 6f;

    // ==================== 运行时状态 ====================
    /** 铅：目标 → 层数 */
    private final ObjectIntMap<Healthc> lead = new ObjectIntMap<>();
    /** 煤：目标 → 层数 */
    private final ObjectIntMap<Healthc> coal = new ObjectIntMap<>();
    /** 孢子夹：目标 → 层数 */
    private final ObjectIntMap<Healthc> spore = new ObjectIntMap<>();
    /** 沙子：目标 → 层数 */
    private final ObjectIntMap<Healthc> sand = new ObjectIntMap<>();
    /** 布：目标 → 「临时盾」层数（决定生成概率 / 半径 / 时长 / 血量） */
    private final ObjectIntMap<Healthc> phaseShield = new ObjectIntMap<>();
    /** 废料：目标 → {剩余层数, 计时} */
    private final ObjectMap<Healthc, float[]> scrap = new ObjectMap<>();
    /** 硅：需要追踪的子弹 */
    private final Seq<Bullet> homing = new Seq<>();
    /** 复用：本帧到期的目标 */
    private final Seq<Healthc> expired = new Seq<>();
    /** 复用：四属性求和结果 */
    private final float[] attr = new float[4];

    private final RaenEffectText text;

    public RaenItemHit() {
        text = RaenEffectText.key("raen.tag.item.name", "D8C48A", this::describe);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public RaenEffectText text() {
        return text;
    }

    // ==================== 命中 ====================

    @Override
    protected void onHit() {
        if (ctxBullet == null || ctxTarget == null || !valid(ctxTarget)) return;

        // 铅的 0 速延迟子弹：命中时先把它自带的范围伤害结算掉
        // （放在最前面：它可能没带任何物品标签，只有这一条标记）
        leadShardBlast();

        long mask = RaenItemTags.maskOf(ctxBullet);
        readAttributes(ctxBullet);

        // 爆炸性在挂标签时抽过签：抽中「范围伤害」的子弹带着 BURST_BOOM（层数 = B×100）
        int burst = RaenBulletMarks.getBulletMark(ctxBullet, BURST_BOOM);

        boolean anyAttr = attr[0] > 0f || attr[3] > 0f || burst > 0;
        if (mask == 0L && !anyAttr) return;

        float damage = ctxDamage;

        // ---- ① 四属性：只有爆炸在命中时结算（燃烧性已在挂标签时转成「燎原」） ----
        // 爆炸性由「经过领域时的那次抽签」决定：抽中范围伤害 ⇒ 每次命中都炸，不再按 B 掷骰
        if (burst > 0) explode(burst / ATTR_SCALE);

        // 放电：按 D/5 概率在目标附近生成一个能量点（10 秒后向最近的能量点放电）
        if (attr[3] > 0f && Mathf.chance(Math.min(1f, attr[3] / Math.max(0.0001f, energyNodeChanceDivisor)))) {
            spawnEnergyNode();
        }

        // ---- ② 物品行为 ----
        if (RaenItemTags.has(mask, Items.lead)) leadHit(damage);
        if (RaenItemTags.has(mask, Items.graphite)) graphiteHit();
        if (RaenItemTags.has(mask, Items.plastanium)) plastaniumHit(damage);
        if (RaenItemTags.has(mask, Items.phaseFabric)) phaseFabricHit(damage);
        if (RaenItemTags.has(mask, Items.titanium) || RaenItemTags.has(mask, Items.tungsten)) knockbackHit(damage);
        if (RaenItemTags.has(mask, Items.surgeAlloy)) surgeHit(damage);
        if (RaenItemTags.has(mask, Items.sporePod)) sporeHit();
        if (RaenItemTags.has(mask, Items.pyratite)) pyratiteHit();
        if (RaenItemTags.has(mask, Items.blastCompound)) blastHit(damage);
        if (RaenItemTags.has(mask, Items.coal)) coalHit();
        if (RaenItemTags.has(mask, Items.sand)) sandHit();
        if (RaenItemTags.has(mask, Items.scrap)) scrapHit();
        if (RaenItemTags.has(mask, Items.thorium)) armorPierceHit();
        if (RaenItemTags.has(mask, Items.oxide)) oxideHit();
        if (RaenItemTags.has(mask, Items.carbide)) carbideHit(damage);
    }

    // ==================== 四属性载体（方块写、命中读） ====================

    /**
     * 把方块当前的「四属性合计」写到子弹上。
     * <p>
     * 只升不降：值没有变大就不动标签 —— 这样既不会每帧改写 {@code bullet.data}，
     * 也不会让两个领域互相把对方的属性抹掉。
     *
     * @param sums 长度 ≥4：{爆炸, 燃烧, 放射, 放电}
     */
    public static void writeAttributes(Bullet bullet, float[] sums) {
        if (bullet == null || sums == null || sums.length < 4) return;
        // 只写「命中时结算」的两项：爆炸性 / 放电性（燃烧在挂标签时就转成「燎原」了）
        writeAttr(bullet, ATTR_B, sums[0]);
        writeAttr(bullet, ATTR_D, sums[3]);
    }

    private static void writeAttr(Bullet bullet, String tag, float value) {
        int encoded = Math.round(Math.max(0f, value) * ATTR_SCALE);
        if (encoded <= 0) return;
        if (RaenBulletMarks.getBulletMark(bullet, tag) >= encoded) return;
        RaenBulletMarks.addBulletMark(bullet, tag, encoded);
    }

    /** 从子弹上读出属性（B / D 会带到命中，C / F 在挂标签时就结算成标签了） */
    private void readAttributes(Bullet bullet) {
        attr[0] = RaenBulletMarks.getBulletMark(bullet, ATTR_B) / ATTR_SCALE;
        attr[1] = 0f;
        attr[2] = 0f;
        attr[3] = RaenBulletMarks.getBulletMark(bullet, ATTR_D) / ATTR_SCALE;
    }

    /**
     * 在目标「碰撞体积 + 2 格」范围内随机取一个<b>整数坐标</b>生成能量点。
     * 能量点没有碰撞体，只是 {@link RaenEnergyNode} 里的一条记录 + 一个光点。
     */
    private void spawnEnergyNode() {
        if (ctxTarget == null) return;

        Team team = ctxTeam != null ? ctxTeam : teamOf(ctxTarget);
        float radius = targetSize(ctxTarget) + Math.max(0f, energyNodeRadiusTiles) * 8f;
        if (radius <= 0f) return;

        // 由管理器负责取整 + 避开已有能量点（不可重叠）
        RaenEnergyNode.spawnInRadius(ctxTarget.x(), ctxTarget.y(), radius, team, attr[3]);
    }

    // ==================== 四属性 ====================

    /**
     * 爆炸：命中处半径 3.6B 格的范围伤害。
     * <p>
     * 伤害 = B（固定）+ 子弹伤害 × (B%)，B 按「100% = 1」记，
     * 但换算成伤害时取百分之 B（B=2.2 → 2.2% 子弹伤害），两个系数分别由
     * {@link #explodeFlatPerPoint} / {@link #explodePercentPerPoint} 调。
     */
    /** 爆炸：半径 / 伤害都按抽签时记下的 B 算（BURST_BOOM 的层数 ÷ 100） */
    private void explode(float b) {
        float radius = b * explodeRadiusPerPoint * 8f;
        float damage = b * explodeFlatPerPoint + ctxDamage * b * explodePercentPerPoint;
        areaDamage(ctxTeam, ctxX, ctxY, radius, damage, null, true);   // 建筑也吃
        Fx.blastExplosion.at(ctxX, ctxY);
    }


    // ==================== 物品行为 ====================

    /**
     * 铅：命中叠层，按「层数%」概率在命中处留一发 <b>0 速子弹</b>
     * （伤害 = 子弹伤害 × 层数%，整份继承标签）——它停在原地不动，
     * 等有单位撞上来才结算，属于「延迟触发」而非即时伤。
     * 引爆时再补一发半径 3 + 0.1×层数 格的范围伤害，见 {@link #leadShardBlast()}。
     */
    private void leadHit(float damage) {
        int stacks = Math.min(leadMaxStacks, lead.get(ctxTarget, 0) + 1);
        lead.put(ctxTarget, stacks);

        if (Mathf.random() >= stacks * leadChancePerStack) return;
        lead.remove(ctxTarget, 0);

        // 碎片不再产碎片（代数上限由 RaenShards 统一控制）
        if (RaenShards.depthExceeded(ctxBullet)) return;

        // 0 速子弹：落在命中处不动，等有东西撞上来才结算（延迟触发）
        Bullet shard = RaenShards.spawn(ctxBullet, ctxTeam, ctxX, ctxY,
                damage * stacks / 100f, 0f, Mathf.random(360f), true);
        if (shard == null) return;

        // 把范围半径（格）记在子弹上，命中时由 leadShardBlast 结算
        RaenBulletMarks.addBulletMark(shard, LEAD_SHARD,
                Math.max(1, Math.round(leadRadiusBaseTiles + stacks * leadRadiusPerStack)));
    }

    /**
     * 铅的延迟子弹命中：以自身为中心打一发 3 + 10%层数 格的范围伤害。
     * <p>
     * 半径在生成时写在 {@link #LEAD_SHARD} 的层数里；结算后立刻摘掉标记，
     * 穿透类子弹（一次命中多个目标）也只炸一次。
     * 直击目标已经吃过子弹本身的伤害，所以范围伤害把它排除。
     */
    private void leadShardBlast() {
        int radiusTiles = RaenBulletMarks.getBulletMark(ctxBullet, LEAD_SHARD);
        if (radiusTiles <= 0) return;

        RaenBulletMarks.removeBulletMark(ctxBullet, LEAD_SHARD);
        areaDamage(ctxTeam, ctxX, ctxY, radiusTiles * 8f, ctxDamage, ctxTarget, true);
        Fx.blastExplosion.at(ctxX, ctxY);
    }

    /** 钛 / 钨：命中附带「子弹伤害 × 比例」的击退（把目标沿弹道方向推开） */
    private void knockbackHit(float damage) {
        if (!(ctxTarget instanceof Unit)) return;

        float force = damage * knockbackDamageRatio;
        if (force <= 0f) return;

        Unit unit = (Unit) ctxTarget;
        float angle;
        if (ctxBullet != null && ctxBullet.dst2(unit) > 1f) {
            angle = Angles.angle(ctxBullet.x, ctxBullet.y, unit.x, unit.y);   // 从子弹指向目标 = 推开
        } else if (ctxBullet != null) {
            angle = ctxBullet.rotation();
        } else {
            return;
        }

        unit.impulse(Angles.trnsx(angle, force), Angles.trnsy(angle, force));
    }

    /** 石墨：5 格麻痹 + 额外 3 点伤害 */
    private void graphiteHit() {
        ctxTarget.damage(graphiteFlatDamage);
        statusArea(StatusEffects.electrified, graphiteRadiusTiles * 8f, graphiteSeconds * 60f);
        Fx.hitLaserBlast.at(ctxX, ctxY, 0f, surgeColor);
    }

    /**
     * 塑钢：1-4 个碎片，在命中点为圆心、半径 3-7 格的圆环上等距生成，
     * 每个碎片朝圆心飞、并刚好越过圆心（速度按半径反算，寿命 = 飞行时间）。
     * <p>
     * ★ 碎片<b>只带追击标签</b>（见 {@link RaenShards#spawnChase}），不继承原子弹的其它标签：
     * 一次塑钢命中会产生多次额外命中，若碎片也带合金（闪电 / 电荷 / 连锁）、布（转命）
     * 之类的「命中即叠层」标签，叠层与触发频率会翻好几倍。
     * <p>
     * ★ 每颗碎片带 0~{@link #plastaniumDelayTicks} 的随机延迟（{@code Time.run}），错峰生成。
     * 延迟期间源子弹可能已被池子回收，所以类型 / 追击层数 / 代数都先抄成局部变量。
     */
    private void plastaniumHit(float damage) {
        if (RaenShards.depthExceeded(ctxBullet)) return;

        int count = Mathf.random(plastaniumMin, plastaniumMax);
        float startAngle = Mathf.random(360f);
        float travel = Math.max(6f, plastaniumTravelTicks);

        // ★ 延迟生成时源子弹可能已回收 ⇒ 现在就把要用的东西抄下来
        final BulletType srcType = ctxBullet == null ? null : ctxBullet.type;
        final int chaseStacks = ctxBullet == null ? 0 : RaenBulletMarks.getBulletMark(ctxBullet, RaenEffectZJ.ID);
        final int depth = ctxBullet == null ? 0 : RaenBulletMarks.getBulletMark(ctxBullet, RaenShards.SHARD);
        final Team team = ctxTeam;
        final float cx = ctxX, cy = ctxY;

        for (int i = 0; i < count; i++) {
            float angle = startAngle + i * 360f / count;
            float radiusTiles = Mathf.random(plastaniumRingMin, plastaniumRingMax);
            float dist = radiusTiles * 8f;

            float px = cx + Angles.trnsx(angle, dist);
            float py = cy + Angles.trnsy(angle, dist);

            // 半程越过圆心：速度 = 2×半径 / 飞行时间
            float speed = dist * 2f / travel;
            float dmg = damage * Mathf.random(plastaniumDamageMin, plastaniumDamageMax);
            float outAngle = angle + 180f;

            float delay = plastaniumDelayTicks > 0f ? Mathf.random(plastaniumDelayTicks) : 0f;
            if (delay <= 0.01f) {
                spawnPlastaniumShard(srcType, team, px, py, dmg, speed, outAngle, travel, chaseStacks, depth);
            } else {
                Time.run(delay, () -> spawnPlastaniumShard(
                        srcType, team, px, py, dmg, speed, outAngle, travel, chaseStacks, depth));
            }
        }
    }

    /** 生成一颗塑钢碎片（飞过圆心即消失，不会继续外飞） */
    private void spawnPlastaniumShard(BulletType type, Team team, float x, float y, float damage,
                                      float speed, float angle, float lifetime, int chaseStacks, int depth) {
        Bullet shard = RaenShards.spawnChase(type, team, x, y, damage, speed, angle, chaseStacks, depth);
        if (shard == null) return;
        shard.lifetime = lifetime;
        shard.time = 0f;
    }

    /**
     * 布：命中施加 1 层转命并叠 1 层「临时盾」；层数越高，越可能在命中处开出一个临时护罩。
     * <p>
     * <ul>
     *   <li>转命：<b>只对单位</b>（转命效果本身限定单位），每次命中 1 层；</li>
     *   <li>临时盾：<b>单位与建筑都生效</b> —— 建筑也叠层、也能在命中处生成护罩
     *       （层数与护罩都不依赖单位属性）；概率 = 层数 × {@link #phaseShieldChancePerStack}
     *       （0.5%/层，封顶 100%），生成后清空层数。半径 / 时长 / 血量都随层数增长，见各字段；</li>
     *   <li>有盾目标：<b>只对单位</b>（建筑没有护盾），额外 +{@link #phaseShieldBonus 12.5%} 伤害、
     *       附带 1.5% 护盾值的伤害（封顶 175% 子弹伤害）、并附加 1% 子弹伤害的真实伤害。</li>
     * </ul>
     */
    private void phaseFabricHit(float damage) {
        if (ctxTarget == null) return;

        // ① 转命：只有单位能叠（效果本身限定单位）
        if (ctxTarget instanceof Unit unit) {
            RaenEffectZM.INSTANCE.applyTo(unit, 1, ctxTeam, damage);
        }

        // ② 临时盾：单位与建筑都会叠层 + 掷概率生成护罩（本条只放开「生成」）
        int stacks = phaseShield.get(ctxTarget, 0) + 1;
        phaseShield.put(ctxTarget, stacks);

        if (Mathf.chance(Math.min(1f, stacks * phaseShieldChancePerStack))) {
            RaenShieldBullet.spawn(ctxTeam, ctxX, ctxY,
                    (phaseShieldRadiusBase + stacks * phaseShieldRadiusPerStack) * 8f,
                    (phaseShieldSecondsBase + stacks * phaseShieldSecondsPerStack) * 60f,
                    phaseShieldHpFlat + damage * (phaseShieldHpBase + stacks * phaseShieldHpPerStack));
            phaseShield.remove(ctxTarget, 0);       // 生成后清层，重新累计
        }

        // ③ 有盾目标：额外伤害 + 护盾值伤害 + 真伤（护盾是单位专属，建筑没有这一步）
        if (ctxTarget instanceof Unit unit && unit.shield > 0f) {
            float bonus = damage * phaseShieldBonus;
            float shieldBonus = Math.min(unit.shield * phaseShieldRatio, damage * phaseShieldCap);
            unit.damage(bonus + shieldBonus);
            trueDamage(unit, damage * phaseShieldTrueRatio);
            Fx.hitLaser.at(ctxX, ctxY, 0f, phaseColor);
        }
    }

    /** 合金：1-4 条闪电 + 66% 1 层 / 33% 2 层 / 1% 3 层连锁 */
    private void surgeHit(float damage) {
        int count = Mathf.random(surgeMin, surgeMax);
        // 长度取整数格、两端都含（Mathf.random(int,int) 是闭区间）：4-16 就是 4~16 都能摇到
        int minLen = Math.max(1, (int)surgeLengthMin);
        int maxLen = Math.max(minLen, (int)Math.min(SURGE_MAX_TILES, surgeLengthMax));
        for (int i = 0; i < count; i++) {
            int length = Mathf.random(minLen, maxLen);
            float dmg = damage * Mathf.random(surgeDamageMin, surgeDamageMax);
            Lightning.create(ctxTeam, surgeLightningColor, dmg, ctxX, ctxY, Mathf.random(360f), length);
        }

        float roll = Mathf.random();
        int chainStacks = roll < surgeChainOneChance ? 1
                : roll < surgeChainOneChance + surgeChainTwoChance ? 2 : 3;
        RaenEffectLS.INSTANCE.applyTo(ctxTarget, chainStacks, ctxTeam, damage);
    }

    /**
     * 孢子夹：命中叠 1 层并施加孢子减速；每层 1% 概率触发「削弱」，
     * 时长 = 基础 + 层数 × 每层追加，触发后清空层数。
     */
    private void sporeHit() {
        if (!(ctxTarget instanceof Unit)) return;

        applyStatus(ctxTarget, StatusEffects.sporeSlowed, sporeSeconds * 60f);

        int stacks = Math.min(sporeMaxStacks, spore.get(ctxTarget, 0) + 1);
        spore.put(ctxTarget, stacks);

        if (Mathf.random() >= stacks * sporeChancePerStack) return;

        spore.remove(ctxTarget, 0);
        applyStatus(ctxTarget, StatusEffects.sapped,
                (sporeSapBaseSeconds + stacks * sporeSapPerStackSeconds) * 60f);
    }

    /** 硫：5 秒燃烧 + 点燃命中处；目标身上有积焰时再补 1 层积焰 */
    private void pyratiteHit() {
        applyStatus(ctxTarget, StatusEffects.burning, burnSeconds * 60f);
        Tile tile = tileAt(ctxX, ctxY);
        if (tile != null) Fires.create(tile);
        Fx.fire.at(ctxX, ctxY);
        addFlameLayerIfAny();
    }

    /** 目标身上已经有积焰印记时，额外施加 1 层（硫 / 爆混的联动） */
    private void addFlameLayerIfAny() {
        if (RaenEffectJY.INSTANCE.has(ctxTarget)) {
            RaenEffectJY.INSTANCE.addLayer(ctxTarget, 1);
        }
    }

    /** 爆混：爆炸 + 5 格 1% 范围伤害（建筑也吃）；目标有积焰时再补 1 层积焰 */
    private void blastHit(float damage) {
        applyStatus(ctxTarget, StatusEffects.blasted, blastSeconds * 60f);
        areaDamage(ctxTeam, ctxX, ctxY, blastRadiusTiles * 8f, damage * blastDamageRatio, null, true);
        Fx.blastExplosion.at(ctxX, ctxY);
        addFlameLayerIfAny();
    }

    /** 煤：叠层，按层数概率触发硫的效果 */
    private void coalHit() {
        int stacks = Math.min(coalMaxStacks, coal.get(ctxTarget, 0) + 1);
        coal.put(ctxTarget, stacks);

        if (Mathf.random() >= stacks * coalChancePerStack) return;
        coal.remove(ctxTarget, 0);
        pyratiteHit();
    }

    /** 废料：叠层，之后每 5 秒消耗 1 层施加 1 秒静止 */
    private void scrapHit() {
        if (!(ctxTarget instanceof Unit)) return;

        float[] state = scrap.get(ctxTarget);
        if (state == null) {
            state = new float[]{0f, 0f};
            scrap.put(ctxTarget, state);
        }
        state[0] = Math.min(scrapMaxStacks, state[0] + 1f);
    }

    /**
     * 沙子：泥泞 + 叠 1 层；每层 1% 概率在目标处立一堵临时墙
     * （生命 50 + 层数，存在 5 + 层数×0.1 秒，可被打掉），触发后清层。
     */
    private void sandHit() {
        applyStatus(ctxTarget, StatusEffects.muddy, mudSeconds * 60f);

        int stacks = Math.min(sandMaxStacks, sand.get(ctxTarget, 0) + 1);
        sand.put(ctxTarget, stacks);

        if (Mathf.random() >= stacks * sandChancePerStack) return;

        if (ctxTeam == null || RaenBlocks.tempWall == null) return;
        // 墙会避开单位和已有方块，最多偏移 RaenTempWall.maxOffsetTiles 格；
        // 到处都放不下时不清层，把这次机会留给下一次命中
        boolean placed = RaenBlocks.tempWall.place(ctxTeam, ctxTarget.x(), ctxTarget.y(),
                wallBaseHealth + stacks * wallHealthPerStack,
                wallBaseSeconds + stacks * wallSecondsPerStack);
        if (placed) sand.remove(ctxTarget, 0);
    }

    /** 氧化物：5 格腐蚀 */
    private void oxideHit() {
        statusArea(StatusEffects.corroded, oxideRadiusTiles * 8f, oxideSeconds * 60f);
    }

    /**
     * 钍：30% 穿甲 —— 引擎按护甲减免掉的伤害补回来一部分，
     * 等效「额外造成 敌方护甲值 × {@link #thoriumArmorPierce} 的伤害」。
     */
    private void armorPierceHit() {
        float armor = armorOf(ctxTarget);
        if (armor <= 0f) return;
        ctxTarget.damage(armor * thoriumArmorPierce);
    }

    /**
     * 碳化物：额外造成「敌方护甲 × 75%」的伤害，并在目标周围 15~25 格的圆环上生成 1 枚动能导弹。
     * <p>
     * 导弹参数：每次命中 1 枚，伤害 = 子弹伤害 × 1%~9%，倍率 1~2.5（飞得越久越高），射程与追踪半径都是 35 格，
     * 并且<b>无视护甲</b>（{@code pierceArmor}）。
     * <p>
     * ⚠ 每枚导弹都要 new 一个 {@link KineticBulletType}：它的 {@code update()} 每帧用
     * {@code type.damage} 重算 {@code b.damage}，共享同一个类型对象会让后发的导弹改掉先发的伤害。
     */
    private void carbideHit(float damage) {
        float armor = armorOf(ctxTarget);
        if (armor > 0f) ctxTarget.damage(armor * carbideArmorRatio);

        int count = Mathf.random(carbideMissileMin, carbideMissileMax);
        if (count <= 0) return;

        final float cx = ctxTarget.x(), cy = ctxTarget.y();
        float offset = Mathf.random(360f);
        float step = 360f / count;

        for (int i = 0; i < count; i++) {
            float angle = offset + step * i;
            float dist = Mathf.random(carbideRingMinTiles, carbideRingMaxTiles) * 8f;
            float x = cx + Angles.trnsx(angle, dist);
            float y = cy + Angles.trnsy(angle, dist);

            // 出生方向朝目标中心，之后交给追踪去锁最近的敌人
            float face = Angles.angle(x, y, cx, cy);

            KineticBulletType missile = new KineticBulletType(
                    damage * Mathf.random(carbideMissileDamageMin, carbideMissileDamageMax),
                    carbideMissileMaxMultiplier,
                    carbideMissileSpeed,
                    carbideMissileRangeTiles,
                    carbideMissileLifetime,
                    carbideMissileDrag);
            missile.minDamageMultiplier = carbideMissileMinMultiplier;
            missile.homingRange = carbideMissileHomingTiles * 8f;
            missile.pierceArmor = true;          // ★ 无视护甲

            Bullet m = missile.create(null, ctxTeam, x, y, face);
            // 生成的导弹不再被领域挂标签：否则「导弹命中 → 又生导弹」会滚雪球（同碎片规则）
            if (m != null) RaenBulletMarks.addBulletMark(m, RaenShards.NO_TAG, 1);
        }
    }

    // ==================== 追踪 ====================

    /**
     * 把这发子弹登记进追踪表。
     *
     * @param rangeTiles 追踪搜索半径（格）：硅用物品定义里的 24，玻璃碎片用 12
     */
    public void track(Bullet bullet, float rangeTiles) {
        if (bullet == null || rangeTiles <= 0f) return;

        int encoded = Math.max(1, Math.round(rangeTiles));
        if (RaenBulletMarks.getBulletMark(bullet, HOMING) < encoded) {
            RaenBulletMarks.addBulletMark(bullet, HOMING, encoded);
        }
        if (!homing.contains(bullet, true)) homing.add(bullet);
    }

    /** 每帧把追踪子弹的速度方向掰向最近的敌人 */
    private void tickHoming(float delta) {
        for (int i = homing.size - 1; i >= 0; i--) {
            Bullet bullet = homing.get(i);
            // 子弹被回收 / 标签被清 → 退出追踪表；标签层数就是搜索半径（格）
            int rangeTiles = (bullet == null || !bullet.isAdded()) ? 0 : RaenBulletMarks.getBulletMark(bullet, HOMING);
            if (rangeTiles <= 0) {
                homing.remove(i);
                continue;
            }

            Unit target = Units.closestEnemy(bullet.team, bullet.x, bullet.y,
                    rangeTiles * 8f, u -> u.isValid() && u.checkTarget(bullet.type.collidesAir, bullet.type.collidesGround));
            if (target == null) continue;

            float speed = bullet.vel.len();
            if (speed < 0.01f) continue;

            float want = Angles.angle(bullet.x, bullet.y, target.x, target.y);
            float next = Angles.moveToward(bullet.vel.angle(), want, homingTurnDegrees * delta);
            bullet.vel.set(Angles.trnsx(next, speed), Angles.trnsy(next, speed));
        }
    }

    // ==================== 持续结算 / 清理 ====================

    @Override
    public void onTick(float delta) {
        tickHoming(delta);
        tickScrap(delta);
    }

    /** 废料：每 5 秒消耗 1 层，施加 1 秒静止 */
    private void tickScrap(float delta) {
        if (scrap.size == 0) return;

        expired.clear();
        final float interval = scrapIntervalSeconds * 60f;

        for (ObjectMap.Entry<Healthc, float[]> entry : scrap) {
            Healthc target = entry.key;
            float[] state = entry.value;
            if (target == null || state == null) continue;

            if (target.dead() || state[0] <= 0f) {
                expired.add(target);
                continue;
            }

            state[1] += delta;
            while (state[1] >= interval && state[0] > 0f) {
                state[1] -= interval;
                state[0] -= 1f;
                applyStatus(target, StatusEffects.unmoving, scrapFreezeSeconds * 60f);
            }
            if (state[0] <= 0f) expired.add(target);
        }

        for (int i = 0; i < expired.size; i++) {
            if (expired.get(i) != null) scrap.remove(expired.get(i));
        }
    }

    /**
     * 目标死亡 / 世界重置时清掉它在叠层表里的记录。
     * <p>
     * ★ 这里必须重写 {@code clearLayer} 而不是 {@code onDeath}：事件分发在调用 {@code onDeath}
     * 之前会先用 {@code has(target)} 过滤，而本效果不往父类的 {@code layers} 里写层数
     * （层数分别记在 lead / coal / scrap 三张表里），过滤永远是 false —— 只有 {@code clearLayer}
     * 是无条件调用的。
     */
    @Override
    public void clearLayer(Healthc target) {
        super.clearLayer(target);
        if (target != null) {
            lead.remove(target, 0);
            coal.remove(target, 0);
            spore.remove(target, 0);
            sand.remove(target, 0);
            phaseShield.remove(target, 0);
            scrap.remove(target);
        }
    }

    @Override
    public void onReset() {
        lead.clear();
        coal.clear();
        spore.clear();
        sand.clear();
        phaseShield.clear();
        scrap.clear();
        homing.clear();
        expired.clear();
    }

    // ==================== 工具 ====================

    /** 范围内给敌方单位施加状态 */
    private void statusArea(StatusEffect effect, float radius, float duration) {
        if (radius <= 0f) return;
        final float x = ctxX, y = ctxY;
        final float r2 = radius * radius;

        Groups.unit.intersect(x - radius, y - radius, radius * 2f, radius * 2f, unit -> {
            if (unit == null || unit.dead() || unit.team == ctxTeam) return;
            if (unit.dst2(x, y) > r2) return;
            unit.apply(effect, duration);
        });
    }

    /** 世界坐标取格子 */
    private static Tile tileAt(float x, float y) {
        return Vars.world == null ? null : Vars.world.tileWorld(x, y);
    }

    /** 目标护甲（单位取 armor，建筑取方块护甲） */
    private static float armorOf(Healthc target) {
        if (target instanceof Unit) return ((Unit) target).armor;
        if (target instanceof Building) return ((Building) target).block.armor;
        return 0f;
    }

    // ==================== 详情文案 ====================

    public String describe() {
        return Core.bundle.format("raen.taghit.title", text.color) + "\n" +
                Core.bundle.get("raen.taghit.intro") + "\n" +
                "  · " + Core.bundle.format("raen.attr.explode",
                        fmt(explodeRadiusPerPoint), fmt(explodeFlatPerPoint), fmt(explodePercentPerPoint * 100f)) + "\n" +
                "  · " + Core.bundle.format("raen.attr.burst", fmt(burstTagShare * 100f)) + "[]\n" +
                "  · " + Core.bundle.format("raen.attr.blaze",
                        fmt(RaenEffectLY.INSTANCE.tagCPerStack * 100f)) + "[]\n" +
                "  · " + Core.bundle.get("raen.attr.radioactive") + "[]\n" +
                "  · " + Core.bundle.format("raen.attr.charge", fmt(chargeTagChance)) + "[]\n" +
                "  · " + Core.bundle.format("raen.attr.spark",
                        fmt(energyNodeChanceDivisor), fmt(energyNodeRadiusTiles),
                        fmt(RaenEnergyNode.lifeSeconds), fmt(RaenEnergyNode.damagePerD),
                        fmt(RaenEnergyNode.chainDelay)) + "[]\n" +
                Core.bundle.get("raen.taghit.footer") + "\n" +
                Core.bundle.get("raen.taghit.itemsHeader") + "\n[]" +
                RaenItemTags.describeAll();
    }

    private static String fmt(float value) {
        if (value == (int) value) return String.valueOf((int) value);
        return String.format("%.2f", value);
    }
}
