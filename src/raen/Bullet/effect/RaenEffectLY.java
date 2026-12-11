package raen.Bullet.effect;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Lines;
import arc.math.Angles;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.StatusEffects;
import mindustry.entities.Fires;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Healthc;
import mindustry.gen.Unit;
import mindustry.graphics.Layer;
import mindustry.world.Tile;
import raen.Bullet.RaenBulletMarks;
import raen.Bullet.RaenEffectBase;
import raen.Bullet.RaenEffectText;

import static raen.Bullet.RaenEffectText.num;

/**
 * 效果 —— 燎原（LiaoYuan）
 * <p>
 * 由「施加领域」方块的四属性<b>燃烧性 C</b> 提供：每满 {@link #tagCPerStack}（200%）给经过的子弹挂 1 层
 * 「燎原」标签，余数按概率再补 1 层（见 {@code RaenApplyBlock.rollAttributeTags}）。
 * 子弹命中时给目标叠 <b>A 层</b>（上限 {@link #aMax}），A 每 {@link #aTickInterval}（10 tick = 1/6 秒）
 * 消耗 1 层、造成 <b>层数 ÷ {@link #dotDivisor}</b> 点普通伤害（吃护甲），并有 (5 + 层数/2)% 概率点燃脚下地面 + 1.25 秒燃烧。
 * <p>
 * <b>A 叠满 50 层</b>时点燃命中处：
 * <ul>
 *   <li>半径 = <b>燃烧性 ÷ 2 + {@link #burstRadiusTiles}（4）格</b>内的敌方单位燃烧 <b>燃烧性 + 3 秒</b>；</li>
 *   <li>清空 A，改为叠加 {@link #bApply}（50）层 <b>B（余烬）</b>。</li>
 * </ul>
 * <b>B（余烬）</b>每 {@link #bTickInterval}（2 秒）结算一次：消耗 {@link #bConsume}（10）层，
 * 连接 <b>碰撞体积 + {@link #linkRangeTiles}（10）格</b>内血量最高的 {@link #linkCount}（3）个目标 ——
 * 各 +1 层 A、3 秒燃烧，并点燃自身到该目标的连线地面；范围内没有目标就在范围内随机点 3 处火。
 * <p>
 * B 结算时若层数 <b>&gt; 50</b>，消耗超出部分：半径 = <b>碰撞体积 + 超出 ÷ {@link #overflowRadiusPerTiles} 格</b>、
 * 伤害 = <b>超出 ÷ {@link #overflowDamageDivisor}</b> 的范围伤害，并在原地留下同半径的余烬领域
 * （{@link #fieldSecondsBase} + 超出 ÷ {@link #fieldSecondsPerExcess} 秒），每秒给范围内目标 +1 层 A。
 * <p>
 * <b>燃烧性记录</b>：子弹携带 A 时把施加方块的燃烧性记在子弹上（{@link #C_MARK}），
 * 施加到目标时把该值记在目标身上，目标只取记录中的<b>最大值</b>参与计算；
 * 由 B / 余烬领域施加的层数没有来源方块，按 {@link #defaultC}（0.1）计。
 * <p>
 * 与其它主标签一致：双端都跑，不加 {@code Vars.net.client()} 守卫；A 的连锁引爆走队列，避免递归爆栈。
 */
public class  RaenEffectLY extends RaenEffectBase {

    /** 子弹标签名：唯一，定下后不要改，否则旧存档/其它方块的标签会失效 */
    public static final String ID = "raenlyWildfire";
    /** 子弹上记录的「施加领域燃烧性」：层数 = 燃烧性 × 100 */
    public static final String C_MARK = "raenlyC";
    public static final RaenEffectLY INSTANCE;

    static {
        INSTANCE = new RaenEffectLY();
        register(INSTANCE);
    }

    // ==================== A 阶段 ====================
    /** 每多少燃烧性挂 1 层标签：2 = 每满 200% 一层 */
    public float tagCPerStack = 2f;
    /** A 的层数上限，也是引爆阈值 */
    public int aMax = 50;
    /** A 的结算间隔（tick）：10 = 1/6 秒 */
    public float aTickInterval = 10f;
    /** 每次结算伤害 = A 层数 ÷ 该值（普通伤害，会被护甲减免） */
    public float dotDivisor = 50f;
    /** 每次结算的点燃概率基数（%） */
    public float igniteChanceBase = 5f;
    /** 每 1 层 A 追加的点燃概率（%） */
    public float igniteChancePerStack = 0.5f;
    /** 点燃时附加的燃烧时间（秒） */
    public float tickBurnSeconds = 1.25f;

    // ==================== 满层引爆 ====================
    /** 引爆半径 = 燃烧性 ÷ 2 + 该值（格） */
    public float burstRadiusTiles = 4f;
    /** 引爆半径里「燃烧性 ÷ 该值」的部分：2 = 燃烧性/2 */
    public float burstRadiusCPer = 2f;
    /** 引爆时敌方单位燃烧时长 = 燃烧性 + 该值（秒） */
    public float burstBurnSeconds = 3f;

    // ==================== B（余烬）阶段 ====================
    /** 引爆时叠加到目标身上的 B 层数 */
    public int bApply = 50;
    /** B 的「正常」层数上限：超过的部分在结算时会被消耗并转化为范围伤害 */
    public int bMax = 50;
    /**
     * B 的绝对层数上限。
     * <p>
     * ★ 每次 A 引爆都会 {@code addB(50)}，而 B 每 2 秒只消耗 10 —— 同一目标被反复引爆时
     * B 会越堆越高，溢出半径 {@code 超出÷6 格} 能涨到几百格（表现为一个巨大的橙色圆圈，
     * 领域还会活上几分钟）。这里把 B 封顶，溢出量自然也就有界了。
     */
    public int bStacksCap = 150;
    /** 溢出范围伤害 / 余烬领域的半径上限（格）：超出部分再多也不超过这个半径 */
    public float overflowMaxRadiusTiles = 16f;
    /** 余烬领域的持续时间上限（秒） */
    public float fieldMaxSeconds = 14f;
    /** B 的结算间隔（tick）：120 = 2 秒 */
    public float bTickInterval = 120f;
    /** 每次结算消耗的 B 层数 */
    public int bConsume = 10;
    /** 连接目标的搜索半径 = 碰撞体积 + 该值（格） */
    public float linkRangeTiles = 10f;
    /** 每次连接的目标个数（按当前血量取最高的几个） */
    public int linkCount = 3;
    /** 被连接目标的燃烧时长（秒） */
    public float linkBurnSeconds = 3f;
    /** 溢出伤害半径 = 碰撞体积 + 超出 × 该值（格）：1/6 → 每 6 层 +1 格 */
    public float overflowRadiusPerTiles = 1f / 6f;
    /** 溢出伤害 = 超出 ÷ 该值 */
    public float overflowDamageDivisor = 8f;
    /** 余烬领域的基础持续时间（秒） */
    public float fieldSecondsBase = 3f;
    /** 余烬领域每 1 层超出追加的持续时间（秒） */
    public float fieldSecondsPerExcess = 0.1f;
    /** B / 余烬领域施加的 A 使用的默认燃烧性 */
    public float defaultC = 0.1f;

    // ==================== 视觉 ====================
    /** 层数文字缩放 */
    public float textScale = 0.25f;
    /** 主题色（琥珀橙） */
    public Color color = Color.valueOf("FF9F1C");
    /** B（余烬）层数文字颜色 */
    public Color emberColor = Color.valueOf("FFD25A");

    private final RaenEffectText text;

    /** B（余烬）层数 */
    private final ObjectMap<Healthc, Integer> bStacks = new ObjectMap<>();
    /** 各目标记录过的最大燃烧性 */
    private final ObjectMap<Healthc, Float> cValues = new ObjectMap<>();
    /** 各目标的施加方队伍（B 结算 / 范围伤害要用） */
    private final ObjectMap<Healthc, Team> teams = new ObjectMap<>();

    /** 复用：A / B 的快照 */
    private final Seq<Healthc> snapshotA = new Seq<>();
    private final Seq<Healthc> snapshotB = new Seq<>();
    /** 复用：领域内待叠层目标 */
    private final Seq<Healthc> fieldTargets = new Seq<>();
    /** 复用：连接候选（按血量排序） */
    private final Seq<Unit> linkCandidates = new Seq<>();
    /** A 引爆队列：连锁引爆走队列而不是递归 */
    private final Seq<Healthc> triggerQueue = new Seq<>();
    private boolean draining = false;
    /** 正在生效的余烬领域 */
    private final Seq<Field> fields = new Seq<>();

    private float aTimer = 0f, bTimer = 0f, fieldTimer = 0f;
    /** 非子弹路径（B / 领域）施加 A 时，临时携带的燃烧性 */
    private float pendingC = 0f;

    /** 一小块余烬领域：每秒给范围内敌方目标 +1 层 A */
    private static class Field {
        float x, y, radius, life;
        Team team;
    }

    public RaenEffectLY() {
        fallbackDamage = 10f;
        text = RaenEffectText.key("raen.tag.ly.name", "FF9F1C", this::describe);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public RaenEffectText text() {
        return text;
    }

    /** 彻底清层（死亡 / 换图）时把 B、燃烧性记录、队伍一起清掉 */
    @Override
    public void clearLayer(Healthc target) {
        super.clearLayer(target);
        if (target != null) {
            bStacks.remove(target);
            cValues.remove(target);
            teams.remove(target);
        }
    }

    // ==================== 命中：叠 A ====================

    @Override
    protected void onHit() {
        if (ctxTarget == null || !valid(ctxTarget)) return;

        // 不给施加方自己人叠层
        if (ctxTeam != null && teamOf(ctxTarget) == ctxTeam) return;

        // ★ 引爆会经 applyTo 重新进入本方法，ctx* / pendingC 都是实例级字段 ⇒ 先把值取干净
        final Healthc target = ctxTarget;
        final Team team = ctxTeam != null ? ctxTeam : teamOf(target);
        final int add = Math.max(1, ctxStacks);

        float c = 0f;
        if (ctxBullet != null) {
            int encoded = RaenBulletMarks.getBulletMark(ctxBullet, C_MARK);
            if (encoded > 0) c = encoded / 100f;
        } else {
            c = pendingC;
        }
        pendingC = 0f;
        if (c <= 0f) c = defaultC;

        // 记录「目标见过的最大燃烧性」
        Float old = cValues.get(target);
        if (old == null || c > old.floatValue()) cValues.put(target, c);

        teams.put(target, team);

        int a = layer(target) + add;
        if (a < aMax) {
            setLayer(target, a);
            return;
        }

        // 满层：入队引爆（先清 A，避免同帧重复触发）
        setLayer(target, 0);
        triggerQueue.add(target);
        drainTriggers();
    }

    /** 逐个执行 A 引爆；嵌套调用只入队，交给外层循环 */
    private void drainTriggers() {
        if (draining) return;
        draining = true;
        try {
            int i = 0;
            while (i < triggerQueue.size) {
                Healthc target = triggerQueue.get(i++);
                if (target == null || !valid(target)) continue;
                burstA(target);
            }
        } finally {
            triggerQueue.clear();
            draining = false;
        }
    }

    /**
     * A 满 50 层的引爆：半径 燃烧性/2 + 4 格内敌方单位燃烧 燃烧性 + 3 秒，
     * 清空 A 并叠加 {@link #bApply} 层 B。
     */
    private void burstA(Healthc target) {
        final float c = Math.max(0f, cOf(target));
        final Team team = teams.get(target) != null ? teams.get(target) : teamOf(target);
        final float x = target.x(), y = target.y();
        final float radius = (c / Math.max(0.0001f, burstRadiusCPer) + burstRadiusTiles) * 8f;
        final float seconds = c + burstBurnSeconds;

        if (radius > 0f) {
            final float r2 = radius * radius;
            Groups.unit.intersect(x - radius, y - radius, radius * 2f, radius * 2f, unit -> {
                if (unit == null || unit.dead() || unit.team == team) return;
                if (unit.dst2(x, y) > r2) return;
                applyStatus(unit, StatusEffects.burning, seconds * 60f);
            });
        }

        spawnFire(target);

        setLayer(target, 0);
        addB(target, bApply);
        teams.put(target, team);
    }

    // ==================== 持续结算 ====================

    @Override
    public void onTick(float delta) {
        tickFields(delta);

        aTimer += delta;
        if (aTimer >= aTickInterval) {
            aTimer = 0f;
            tickA();
        }

        bTimer += delta;
        if (bTimer >= bTickInterval) {
            bTimer = 0f;
            tickB();
        }
    }

    /** A 每 10 tick：消耗 1 层 + 层数/50 真伤 + 概率点燃脚下 */
    private void tickA() {
        if (layers.size == 0) return;

        snapshotA.clear();
        for (ObjectMap.Entry<Healthc, Integer> entry : layers) {
            snapshotA.add(entry.key);
        }

        for (int i = 0; i < snapshotA.size; i++) {
            Healthc target = snapshotA.get(i);
            if (target == null) continue;

            int a = layer(target);
            if (!valid(target) || a <= 0) {
                setLayer(target, 0);
                prune(target);
                continue;
            }

            target.damage(a / Math.max(1f, dotDivisor));   // 普通伤害：走护甲 / 减伤
            if (!valid(target)) {
                setLayer(target, 0);
                prune(target);
                continue;
            }

            if (Mathf.chance((igniteChanceBase + a * igniteChancePerStack) / 100f)) {
                spawnFire(target);
                applyStatus(target, StatusEffects.burning, tickBurnSeconds * 60f);
            }

            int next = a - 1;
            if (next <= 0) {
                setLayer(target, 0);
                prune(target);
            } else {
                setLayer(target, next);
            }
        }
    }

    /** B 每 2 秒：溢出结算 → 连接 3 个目标 → 消耗 10 层 */
    private void tickB() {
        if (bStacks.size == 0) return;

        snapshotB.clear();
        for (ObjectMap.Entry<Healthc, Integer> entry : bStacks) {
            snapshotB.add(entry.key);
        }

        for (int i = 0; i < snapshotB.size; i++) {
            Healthc target = snapshotB.get(i);
            if (target == null) continue;

            int b = bOf(target);
            if (!valid(target) || b <= 0) {
                removeB(target);
                prune(target);
                continue;
            }

            Team team = teams.get(target);
            if (team == null) team = teamOf(target);

            // 溢出：超过 bMax 的部分一次性消耗，换成范围伤害 + 余烬领域
            if (b > bMax) {
                overflow(target, team, b - bMax);
                b = bMax;
                setB(target, b);
                if (!valid(target)) {
                    removeB(target);
                    prune(target);
                    continue;
                }
            }

            link(target, team);

            b -= bConsume;
            if (b <= 0) {
                removeB(target);
                prune(target);
            } else {
                setB(target, b);
            }
        }
    }

    /** 溢出结算：范围伤害 + 原地留一个同半径的余烬领域 */
    private void overflow(Healthc target, Team team, int excess) {
        if (excess <= 0) return;

        // 半径 / 时长都要封顶：B 被反复引爆时「超出」可能很大，不封会画出几百格的大圆圈
        float bonusTiles = Math.min(Math.max(0f, excess) * Math.max(0f, overflowRadiusPerTiles),
                Math.max(0f, overflowMaxRadiusTiles));
        float radius = targetSize(target) + bonusTiles * 8f;
        float damage = excess / Math.max(1f, overflowDamageDivisor);
        if (damage > 0f && radius > 0f) {
            areaDamage(team, target.x(), target.y(), radius, damage, null, true);
        }
        float seconds = Math.min(fieldSecondsBase + excess * fieldSecondsPerExcess,
                Math.max(0f, fieldMaxSeconds));
        addField(target.x(), target.y(), radius, seconds, team);
    }

    /** 连接：取范围内当前血量最高的 3 个敌方目标，各 +1 层 A、3 秒燃烧并点燃连线；没有目标就随机点 3 处火 */
    private void link(Healthc target, Team team) {
        final float x = target.x(), y = target.y();
        final float range = targetSize(target) + Math.max(0f, linkRangeTiles) * 8f;
        if (range <= 0f) return;

        final float r2 = range * range;
        linkCandidates.clear();
        Groups.unit.intersect(x - range, y - range, range * 2f, range * 2f, unit -> {
            if (unit == null || unit.dead() || unit.team == team) return;
            if (unit.dst2(x, y) > r2) return;
            linkCandidates.add(unit);
        });

        if (linkCandidates.size == 0) {
            for (int i = 0; i < linkCount; i++) {
                float ang = Mathf.random(360f);
                float dist = Mathf.random(range);
                ignitePoint(x + Angles.trnsx(ang, dist), y + Angles.trnsy(ang, dist));
            }
            return;
        }

        // 血量高的优先（并列时保持遍历顺序，不再额外排序）
        linkCandidates.sort((a, b) -> Float.compare(b.health(), a.health()));

        int n = Math.min(linkCount, linkCandidates.size);
        for (int i = 0; i < n; i++) {
            Unit unit = linkCandidates.get(i);
            if (unit == null || !valid(unit)) continue;

            applyAWithC(unit, team, defaultC);
            applyStatus(unit, StatusEffects.burning, linkBurnSeconds * 60f);
            igniteLine(x, y, unit.x(), unit.y());
        }
    }

    // ==================== 余烬领域 ====================

    private void addField(float x, float y, float radius, float seconds, Team team) {
        if (radius <= 0f || seconds <= 0f) return;
        Field field = new Field();
        field.x = x;
        field.y = y;
        field.radius = radius;
        field.life = seconds;
        field.team = team;
        fields.add(field);
    }

    /** 领域推进：每 60 tick 给范围内敌方目标 +1 层 A */
    private void tickFields(float delta) {
        if (fields.size == 0) return;

        fieldTimer += delta;
        boolean applyA = fieldTimer >= 60f;
        if (applyA) fieldTimer = 0f;

        for (int i = fields.size - 1; i >= 0; i--) {
            Field field = fields.get(i);
            if (applyA) applyFieldA(field);

            field.life -= delta / 60f;
            if (field.life <= 0f) fields.remove(i);
        }
    }

    private void applyFieldA(Field field) {
        final float r2 = field.radius * field.radius;
        fieldTargets.clear();

        Groups.unit.intersect(field.x - field.radius, field.y - field.radius,
                field.radius * 2f, field.radius * 2f, unit -> {
                    if (unit == null || unit.dead() || unit.team == field.team) return;
                    if (unit.dst2(field.x, field.y) > r2) return;
                    fieldTargets.add(unit);
                });

        eachBuilding(field.x, field.y, field.radius, build -> {
            if (build == null || build.dead() || build.team == field.team) return;
            fieldTargets.add(build);
        });

        // ★ 先收集后叠层：叠层可能引爆、伤害会击杀目标，边遍历边结算会漏
        for (int i = 0; i < fieldTargets.size; i++) {
            applyAWithC(fieldTargets.get(i), field.team, defaultC);
        }
    }

    // ==================== 工具 ====================

    /** 用指定燃烧性施加 1 层 A（非子弹路径） */
    private void applyAWithC(Healthc target, Team team, float c) {
        if (target == null || !valid(target)) return;
        pendingC = c;
        applyTo(target, 1, team, 0f);
        pendingC = 0f;
    }

    /** 目标记录的最大燃烧性（没记录过就用默认值） */
    private float cOf(Healthc target) {
        Float value = target == null ? null : cValues.get(target);
        return value == null ? defaultC : value.floatValue();
    }

    private int bOf(Healthc target) {
        if (target == null) return 0;
        Integer value = bStacks.get(target);
        return value == null ? 0 : value.intValue();
    }

    private void addB(Healthc target, int amount) {
        if (target == null || amount <= 0) return;
        setB(target, bOf(target) + amount);
    }

    private void setB(Healthc target, int value) {
        if (target == null) return;
        // ★ 封顶：B 只在这里写，卡住上限就卡住了溢出半径 / 伤害 / 领域时长
        int capped = Math.min(value, Math.max(1, bStacksCap));
        if (capped <= 0) bStacks.remove(target);
        else bStacks.put(target, capped);
    }

    private void removeB(Healthc target) {
        if (target != null) bStacks.remove(target);
    }

    /** A、B 都清空后，把燃烧性 / 队伍记录也一并清掉 */
    private void prune(Healthc target) {
        if (target == null) return;
        if (layer(target) > 0 || bOf(target) > 0) return;
        cValues.remove(target);
        teams.remove(target);
        bStacks.remove(target);
    }

    /** 在指定世界坐标点一处火 */
    private static void ignitePoint(float x, float y) {
        if (Vars.world == null) return;
        Tile tile = Vars.world.tileWorld(x, y);
        if (tile != null) Fires.create(tile);
    }

    /** 沿两点连线每隔 1 格点一处火 */
    private static void igniteLine(float x1, float y1, float x2, float y2) {
        float dist = Mathf.dst(x1, y1, x2, y2);
        int steps = Math.max(1, (int) (dist / 8f));
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            ignitePoint(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t);
        }
    }

    // ==================== 绘制 ====================

    @Override
    public void onDraw() {
        // A 层数（槽位 6）
        if (layers.size > 0) {
            for (ObjectMap.Entry<Healthc, Integer> entry : layers) {
                Healthc target = entry.key;
                int a = entry.value == null ? 0 : entry.value;
                if (target == null || a <= 0) continue;

                tmpColor.set(color);
                tmpColor.a = 0.9f;
                drawStacks(target, 6, String.valueOf(a), textScale, tmpColor);
            }
        }

        // B（余烬）层数（槽位 7）
        if (bStacks.size > 0) {
            for (ObjectMap.Entry<Healthc, Integer> entry : bStacks) {
                Healthc target = entry.key;
                int b = entry.value == null ? 0 : entry.value;
                if (target == null || b <= 0) continue;

                tmpColor.set(emberColor);
                tmpColor.a = 0.9f;
                drawStacks(target, 7, "B" + b, textScale, tmpColor);
            }
        }

        // 余烬领域：淡淡的一圈橙色
        if (fields.size > 0) {
            Draw.z(Layer.effect);
            Lines.stroke(2f);
            for (int i = 0; i < fields.size; i++) {
                Field field = fields.get(i);
                float alpha = Mathf.clamp(field.life / 1.5f) * 0.55f;
                Draw.color(color.r, color.g, color.b, alpha);
                Lines.circle(field.x, field.y, field.radius);
            }
            Draw.reset();
        }
    }

    // ==================== 目标被摧毁 / 世界重置 ====================

    @Override
    public void onDeath(Healthc target) {
        if (target != null) {
            bStacks.remove(target);
            cValues.remove(target);
            teams.remove(target);
        }
        super.onDeath(target);
    }

    @Override
    public void onReset() {
        aTimer = 0f;
        bTimer = 0f;
        fieldTimer = 0f;
        pendingC = 0f;
        bStacks.clear();
        cValues.clear();
        teams.clear();
        snapshotA.clear();
        snapshotB.clear();
        fieldTargets.clear();
        linkCandidates.clear();
        triggerQueue.clear();
        fields.clear();
        draining = false;
    }

    // ==================== 详情页文本 ====================

    public String describe() {
        return Core.bundle.format("raen.tag.ly.title", text.color) + "\n" +
                Core.bundle.format("raen.tag.ly.l1", num(tagCPerStack * 100f), aMax) + "\n" +
                Core.bundle.format("raen.tag.ly.l2", (int) aTickInterval, num(dotDivisor)) + "\n" +
                "  · " + Core.bundle.format("raen.tag.ly.l3", num(igniteChanceBase),
                num(1f / Math.max(0.0001f, igniteChancePerStack)), num(tickBurnSeconds)) + "\n" +
                Core.bundle.format("raen.tag.ly.l4", aMax, num(burstRadiusTiles),
                num(burstBurnSeconds), bApply) + "\n" +
                "  · " + Core.bundle.format("raen.tag.ly.l5", num(bTickInterval / 60f), bConsume,
                num(linkRangeTiles), linkCount, num(linkBurnSeconds)) + "\n" +
                "  · " + Core.bundle.format("raen.tag.ly.l6", bMax,
                num(1f / Math.max(0.0001f, overflowRadiusPerTiles)), num(overflowDamageDivisor),
                num(fieldSecondsBase), num(1f / Math.max(0.0001f, fieldSecondsPerExcess))) + "\n" +
                Core.bundle.format("raen.tag.ly.l7", num(defaultC));
    }
}
