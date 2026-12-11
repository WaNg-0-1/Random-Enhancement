package raen.Bullet.effect;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Lines;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Healthc;
import mindustry.graphics.Layer;
import raen.Bullet.RaenEffectBase;
import raen.Bullet.RaenEffectText;

import static raen.Bullet.RaenEffectText.num;

/**
 * 效果 —— 聚爆（JuBao）
 * <p>
 * <b>来源：</b>「施加领域」方块的四属性<b>爆炸性 B</b> —— 子弹经过领域时抽签（B 概率，封顶 100%），
 * 抽中「聚爆」就给这颗子弹挂 1 层标签（见 {@code RaenApplyBlock#rollExplosiveBurst}）；
 * 另外标印 / 光环也可以把它挂到子弹上。
 * 它<b>不在</b>主标签阶梯里，也<b>不参与</b>随机主标签（{@code RaenApplyBlock.randomExclude} 里有它的 id）。
 * <p>
 * 机制：每次命中叠 1 层，上限 15 层；<b>叠到第 15 层时清空层数</b>，在目标处引爆一次：
 * <ul>
 *   <li>半径 = <b>目标碰撞体积 + {@link #radiusBonusTiles} 格</b>（2×2 单位 = 2 + 3 = 5 格）——
 *       大体积单位不会因为「爆心在体内」而炸不到旁边的小单位；</li>
 *   <li>伤害 = <b>施加第 15 层的那发子弹的伤害</b> × {@link #damageRatio}（25%）+ {@link #damageBasics}
 *       （固定 5）—— 子弹伤害再低也有个保底；</li>
 *   <li>若这第 15 层是<b>上一次爆炸的范围伤害</b>叠出来的，就以上一次爆炸的实际伤害为基数按同一公式算，
 *       所以几个目标挤在一起互相引爆时连锁会<b>收敛</b>到固定上限，不会无限放大；</li>
 *   <li>爆炸打到的<b>其它</b>目标各 +1 层 —— 所以一发炸出去可能把旁边 14 层的目标也点着，
 *       形成连锁引爆。</li>
 *   <li>同一个目标两次引爆之间有 {@link #retriggerDelay}（1.5 秒 = 90 tick）的硬直：这期间再叠满
 *       也<b>不会清层</b>，就卡在 15 层，硬直结束的瞬间补炸一次；补炸用的是「把它顶满的那一发」
 *       的伤害基数，所以被 AOE 顶满时同样按那次 AOE 的 25% 算。</li>
 *   <li>引爆后还有 {@link #applyLockTicks}（0.25 秒 = 15 tick）的<b>不可施加</b>窗口：
 *       这段时间命中不会叠层，避免下一发子弹立刻重新起层。</li>
 *   <li>连锁引爆走<b>队列</b>（{@link #queue}）而不是递归：密集基地里一次连锁能嵌几百层，
 *       直接递归会把安卓 1MB 的栈撑爆（StackOverflowError）；硬直也在<b>入队时</b>就设，
 *       否则同一目标会在一帧里被反复引爆。</li>
 * </ul>
 * 爆炸<b>不给引爆者自己叠层</b>：它的层数刚被清空，再挂 1 层会变成「炸完还剩 1 层」的怪状态；
 * 爆炸伤害本身仍然会打到它（它就在爆心）。
 * <p>
 * 与其它主标签一致：双端都跑（子弹与建筑都是各端模拟的），不加 {@code Vars.net.client()} 守卫。
 */
public class RaenEffectJB extends RaenEffectBase {

    /** 子弹标签名：唯一，定下后不要改，否则旧存档/其它方块的标签会失效 */
    public static final String ID = "raenjbBurst";
    public static final RaenEffectJB INSTANCE;

    static {
        INSTANCE = new RaenEffectJB();
        register(INSTANCE);          // ★ 必须，注册进全局分发（不实装时静态块不会执行）
    }

    // ==================== 可调参数 ====================
    /** 触发阈值（层数）：叠到这个数就清空并引爆 */
    public int maxStacks = 15;
    /** 爆炸半径在「目标碰撞体积」之外额外加的格数：2×2 单位 = 2 + 3 = 5 格 */
    public float radiusBonusTiles = 3f;
    /** 伤害比例：造成「触发那一发的子弹伤害 × 该值 + {@link #damageBasics}」的范围伤害 */
    public float damageRatio = 0.25f;
    /** 爆炸的固定基础伤害：子弹伤害再低，爆炸也至少有这么多 */
    public float damageBasics = 5f;
    /** 爆炸给范围内其它目标叠的层数 */
    public int splashStacks = 1;
    /** 同一个目标两次引爆之间的硬直（tick）：90 = 1.5 秒 */
    public float retriggerDelay = 90f;
    /** 引爆后的「不可施加」窗口（tick）：15 = 0.25 秒，这段时间命中不会叠层 */
    public float applyLockTicks = 15f;
    /** 层数文字缩放（和其它效果保持一致，不挡视线） */
    public float textScale = 0.25f;
    /** 爆炸圈视觉的存活时间（秒） */
    public float ringLife = 0.25f;
    /** 主题色（玫红） */
    public Color color = Color.valueOf("FF3D6E");

    private final RaenEffectText text;
    /** 爆炸圈，纯视觉 */
    private final Seq<Ring> rings = new Seq<>();
    /**
     * 各目标的引爆硬直：[0] = 剩余 tick（>0 表示冷却中），[1] = 冷却期间顶满 15 层时
     * 记下的「那一发」的伤害基数（冷却结束补炸时用）。
     * ★ 用 float[] 而不是 Float：for-each 迭代出来的 {@code Entry.value} 是槽位值的拷贝，
     * 直接写 {@code entry.value = x} 不会生效，只能改数组内部。
     */
    private final ObjectMap<Healthc, float[]> cooldowns = new ObjectMap<>();
    /** 复用：本帧冷却结束的目标 */
    private final Seq<Healthc> expired = new Seq<>();
    /** 各目标当前的施加方队伍（硬直结束补炸时要用） */
    private final ObjectMap<Healthc, Team> teams = new ObjectMap<>();
    /** 各目标剩余的「不可施加」时间（引爆后 0.25 秒内命中不叠层） */
    private final ObjectMap<Healthc, float[]> applyLocks = new ObjectMap<>();
    /** 复用：本帧到期的不可施加记录 */
    private final Seq<Healthc> lockExpired = new Seq<>();
    /**
     * 待引爆队列：连锁引爆走队列而不是递归。
     * <p>
     * ★ 密集基地里一次连锁能有几百层嵌套（实测 783 层直接把安卓 1MB 栈撑爆 → StackOverflowError），
     * 改成队列后嵌套的 {@code detonate} 只入队就返回，递归深度恒为常数。
     */
    private final Seq<Blast> queue = new Seq<>();
    /** 是否正在排空队列（嵌套调用只入队，交给外层循环处理） */
    private boolean draining = false;

    /** 一次待执行的引爆 */
    private static class Blast {
        Healthc target;
        Team team;
        float baseDamage;
    }

    /** 一次爆炸的收缩圈 */
    private static class Ring {
        float x, y, radius, life;
    }

    public RaenEffectJB() {
        // 直接施加（没有子弹）时的等效子弹伤害
        fallbackDamage = 10f;
        text = RaenEffectText.key("raen.tag.jb.name", "FF3D6E", this::describe);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public RaenEffectText text() {
        return text;
    }

    /** 清层时一并清掉施加方记录（硬直记录不在这里清：那是跨清层的独立计时） */
    @Override
    public void clearLayer(Healthc target) {
        super.clearLayer(target);
        if (target != null) teams.remove(target);
    }

    // ==================== 命中时 ====================

    @Override
    protected void onHit() {
        if (ctxTarget == null || !valid(ctxTarget)) return;

        // 不给施加方自己人叠层
        if (ctxTeam != null && teamOf(ctxTarget) == ctxTeam) return;

        // 刚炸过的目标有 0.25 秒的「不可施加」窗口：这段时间命中不叠层（也不记队伍）
        float[] lock = applyLocks.get(ctxTarget);
        if (lock != null && lock[0] > 0f) return;

        // ★ 引爆会把范围内的其它目标顶到 15 层、重新进入本方法（经 applyTo），而 ctx* 是实例级字段、
        //   重入后会覆盖 ⇒ 先把这次要用的值全部取出来
        final Healthc target = ctxTarget;
        final Team team = ctxTeam != null ? ctxTeam : teamOf(target);
        final float baseDamage = ctxDamage;
        final int add = Math.max(1, ctxStacks);

        final int cur = layer(target);
        int stacks = cur + add;
        if (stacks < maxStacks) {
            setLayer(target, stacks);
            teams.put(target, team);
            return;
        }

        // 冷却中：先卡在 15 层，等冷却结束再补炸（用 cd[1] 记住是哪一发把它顶满的）
        float[] cd = cooldowns.get(target);
        if (cd != null && cd[0] > 0f) {
            setLayer(target, maxStacks);
            if (cur < maxStacks) cd[1] = baseDamage;
            teams.put(target, team);
            return;
        }

        // 不在冷却：立刻引爆
        detonate(target, team, baseDamage);
    }

    /**
     * 引爆入口：<b>先上硬直</b>，再把这次引爆塞进队列，最后由最外层统一排空。
     * <p>
     * ★ 硬直必须在<b>入队时</b>就设：旧写法是「引爆完再设」，而引爆过程中自己还会被别人的爆炸
     * 重新叠到 15 层，于是同一目标在一帧里反复引爆，连锁停不下来。
     */
    private void detonate(Healthc target, Team team, float baseDamage) {
        if (target == null || !valid(target)) return;

        startCooldown(target);
        lockApply(target);

        Blast blast = new Blast();
        blast.target = target;
        blast.team = team;
        blast.baseDamage = baseDamage;
        queue.add(blast);

        drain();
    }

    /** 逐个执行队列里的引爆；已经在排空时（嵌套调用）直接返回，交给外层循环处理 */
    private void drain() {
        if (draining) return;
        draining = true;
        try {
            int i = 0;
            while (i < queue.size) {
                Blast blast = queue.get(i++);
                Healthc target = blast.target;
                // 排队期间可能已经被别的爆炸炸死了 / 被移出世界，死了就不再引爆（层数由 onDeath 清）
                if (target == null || !valid(target)) continue;

                // 先清空层数再引爆（顺序不能反，否则爆炸叠的 1 层会和旧层数混在一起）
                clearLayer(target);
                explode(target, blast.team, blast.baseDamage);
            }
        } finally {
            // 异常时也清干净，避免残留的引爆在下一帧被重复执行
            queue.clear();
            draining = false;
        }
    }

    // ==================== 引爆 ====================

    /**
     * 在 {@code source} 处引爆一次。
     *
     * @param baseDamage 触发这次爆炸的伤害基数：直接命中时是那发子弹的伤害，
     *                   连锁时是<b>上一次爆炸的实际范围伤害</b>（按同一公式换算，连锁会收敛）
     */
    private void explode(Healthc source, Team team, float baseDamage) {
        if (source == null) return;

        final float x = source.x(), y = source.y();
        // 半径 = 目标碰撞体积 + 额外格数：大体积单位的爆心在身体内部，
        // 固定 4.5 格会让它炸不到紧贴着的小单位，所以按体型撑开
        final float radius = targetSize(source) + Math.max(0f, radiusBonusTiles) * 8f;
        if (radius <= 0f) return;

        // ① 范围伤害：只打不属于 team 的单位与建筑（爆心的目标自己也会吃到）
        float damage = Math.max(0f, baseDamage) * damageRatio + damageBasics;
        if (damage > 0f) {
            areaDamage(team, x, y, radius, damage, null, true);
        }

        // ② 视觉
        addRing(x, y, radius);

        // ③ 这次范围伤害也会叠层：被炸到的其它目标各 +1 层，可能连锁引爆
        if (splashStacks > 0) {
            stackInRadius(x, y, radius, team, source, damage);
        }
    }

    /**
     * 给爆炸范围内的其它目标各叠 {@link #splashStacks} 层。
     * <p>
     * ★ 列表<b>每次都新建</b>：连锁引爆会递归进这个方法，用字段的话内层 clear 会把外层正在遍历的
     * 列表清空（和 {@code RaenEffectBase#eachBuilding} 的去重集合不是一回事）。
     * <p>
     * 叠层时把<b>这次爆炸的实际伤害</b>当成「等效子弹伤害」传下去：下游目标如果因此满 15 层，
     * 它炸出来的是「这次爆炸 × {@link #damageRatio} + {@link #damageBasics}」—— 一串目标挤在一起
     * 互相引爆时每级都按同一公式收敛到上限（≈ damageBasics / (1 - damageRatio)），不会无限放大；
     * {@code splashDamage} 量为 0 时才退回 {@link #fallbackDamage}。
     */
    private void stackInRadius(float x, float y, float radius, Team team, Healthc exclude, float splashDamage) {
        final float r2 = radius * radius;
        Seq<Healthc> targets = new Seq<>();

        Groups.unit.intersect(x - radius, y - radius, radius * 2f, radius * 2f, unit -> {
            if (unit == null || unit.dead() || unit == exclude || unit.team == team) return;
            if (unit.dst2(x, y) > r2) return;
            targets.add(unit);
        });

        eachBuilding(x, y, radius, build -> {
            if (build == null || build.dead() || build == exclude || build.team == team) return;
            targets.add(build);
        });

        // ★ 先收集后叠层：叠层可能连锁引爆，引爆会伤害/击杀单位，边遍历边结算会漏目标
        for (int i = 0; i < targets.size; i++) {
            applyTo(targets.get(i), splashStacks, team, splashDamage);
        }
    }

    // ==================== 视觉 ====================

    private void addRing(float x, float y, float radius) {
        Ring ring = new Ring();
        ring.x = x;
        ring.y = y;
        ring.radius = radius;
        ring.life = ringLife;
        rings.add(ring);
    }

    private void tickRings(float delta) {
        if (rings.size == 0) return;
        for (int i = rings.size - 1; i >= 0; i--) {
            Ring ring = rings.get(i);
            ring.life -= delta / 60f;       // delta 是 tick，ringLife 是秒
            if (ring.life <= 0f) rings.remove(i);
        }
    }

    @Override
    public void onTick(float delta) {
        tickRings(delta);
        tickCooldowns(delta);
        tickApplyLocks(delta);
    }

    // ==================== 引爆硬直 ====================

    /** 引爆后给目标一个 {@link #applyLockTicks} 的「不可施加」窗口 */
    private void lockApply(Healthc target) {
        if (target == null || applyLockTicks <= 0f) return;

        float[] lock = applyLocks.get(target);
        if (lock == null) applyLocks.put(target, new float[]{applyLockTicks});
        else lock[0] = applyLockTicks;
    }

    /** 推进「不可施加」窗口，到期的记录顺手清掉 */
    private void tickApplyLocks(float delta) {
        if (applyLocks.size == 0) return;

        lockExpired.clear();
        for (ObjectMap.Entry<Healthc, float[]> entry : applyLocks) {
            if (entry.value == null) continue;
            entry.value[0] -= delta;             // ★ 只能改数组内部
            if (entry.value[0] <= 0f) lockExpired.add(entry.key);
        }

        for (int i = 0; i < lockExpired.size; i++) {
            applyLocks.remove(lockExpired.get(i));
        }
    }

    /** 让目标进入 {@link #retriggerDelay} 的引爆硬直（已经死了就不用记了） */
    private void startCooldown(Healthc target) {
        if (target == null || target.dead()) return;

        float[] cd = cooldowns.get(target);
        if (cd == null) {
            cooldowns.put(target, new float[]{retriggerDelay, 0f});
        } else {
            cd[0] = retriggerDelay;
            cd[1] = 0f;
        }
    }

    /**
     * 推进硬直；冷却结束且层数仍然卡在 15 层的目标在这里补炸。
     * <p>
     * ★ 先遍历倒计时、再统一处理到期目标：补炸会连锁引爆、往 map 里塞新的硬直记录，
     * 边迭代边改 map 会把还没处理到的目标漏掉。
     */
    private void tickCooldowns(float delta) {
        if (cooldowns.size == 0) return;

        expired.clear();
        for (ObjectMap.Entry<Healthc, float[]> entry : cooldowns) {
            if (entry.value == null || entry.value[0] <= 0f) continue;
            entry.value[0] -= delta;                 // ★ 只能改数组内部，写 entry.value 不生效
            if (entry.value[0] <= 0f) expired.add(entry.key);
        }

        for (int i = 0; i < expired.size; i++) {
            Healthc target = expired.get(i);
            if (target == null) continue;

            float[] cd = cooldowns.get(target);
            // cd[0] > 0 ⇒ 处理前面的目标时，连锁引爆已经让它重新进入了硬直，别再动它
            if (cd == null || cd[0] > 0f) continue;

            if (target.dead()) {
                cooldowns.remove(target);
                continue;
            }

            // 冷却结束但没叠满：只是解除硬直，之后满 15 层照常立刻引爆
            if (layer(target) < maxStacks) {
                cooldowns.remove(target);
                continue;
            }

            Team team = teams.get(target);
            if (team == null) {
                cooldowns.remove(target);
                continue;
            }

            float baseDamage = cd[1];
            // ★ 补炸也要先上硬直：否则这次爆炸的连锁会把它重新叠到 15 层，又在同一帧里再炸一次
            startCooldown(target);
            lockApply(target);
            clearLayer(target);
            explode(target, team, baseDamage);

            // 补炸完再进一轮硬直；这次炸死了就清掉记录（onDeath 可能已经删过，remove 是幂等的）
            if (target.dead()) cooldowns.remove(target);
            else {
                cd[0] = retriggerDelay;
                cd[1] = 0f;
            }
        }
    }

    @Override
    public void onDraw() {
        // 层数文字（槽位 5：1 积焰 / 2 电荷 / 3 中毒 / 4 窃取 已占用）
        if (layers.size > 0) {
            for (ObjectMap.Entry<Healthc, Integer> entry : layers) {
                Healthc target = entry.key;
                int stacks = entry.value == null ? 0 : entry.value;
                if (target == null || target.dead() || stacks <= 0) continue;

                tmpColor.set(color);
                tmpColor.a = 0.9f;
                drawStacks(target, 5, String.valueOf(stacks), textScale, tmpColor);
            }
        }

        // 爆炸圈：外圈从满半径向内收（“聚”），内圈白热，同时淡出
        if (rings.size > 0) {
            Draw.z(Layer.effect);
            for (int i = 0; i < rings.size; i++) {
                Ring ring = rings.get(i);
                float progress = 1f - ring.life / Math.max(ringLife, 0.001f);   // 0 → 1
                float alpha = (1f - progress) * 0.9f;

                Lines.stroke(3f);
                Draw.color(color.r, color.g, color.b, alpha);
                Lines.circle(ring.x, ring.y, ring.radius * (1f - 0.55f * progress));

                Lines.stroke(1.5f);
                Draw.color(1f, 1f, 1f, alpha * 0.8f);
                Lines.circle(ring.x, ring.y, ring.radius * (0.55f - 0.35f * progress));
            }
            Draw.reset();
        }
    }

    // ==================== 目标被摧毁 / 世界重置 ====================

    @Override
    public void onDeath(Healthc target) {
        if (target != null) {
            cooldowns.remove(target);
            applyLocks.remove(target);
        }
        super.onDeath(target);       // ★ 父类负责清层；死亡不引爆（需求只要求满 15 层触发）
    }

    @Override
    public void onReset() {
        rings.clear();
        cooldowns.clear();
        expired.clear();
        queue.clear();
        draining = false;
        teams.clear();
        applyLocks.clear();
        lockExpired.clear();
    }

    // ==================== 详情页文本 ====================

    public String describe() {
        return Core.bundle.format("raen.tag.jb.title", text.color) + "\n" +
                Core.bundle.format("raen.tag.jb.l1", maxStacks) + "\n" +
                Core.bundle.format("raen.tag.jb.l2", maxStacks, num(radiusBonusTiles)) + "\n" +
                "  · " + Core.bundle.format("raen.tag.jb.l3",
                num(damageRatio * 100f), num(damageBasics)) + "\n" +
                Core.bundle.get("raen.tag.jb.l4") + "\n" +
                Core.bundle.format("raen.tag.jb.l5", splashStacks) + "\n" +
                Core.bundle.format("raen.tag.jb.l6",
                num(retriggerDelay / 60f), num(applyLockTicks / 60f)) + "\n" +
                Core.bundle.get("raen.tag.jb.l7");
    }
}
