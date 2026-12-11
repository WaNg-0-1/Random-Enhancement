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
 * 效果 —— 窃取（QieQu）
 * <p>
 * 命中目标时叠 1 层（上限 5 层）；之后<b>每 1.25 秒消耗 1 层并结算一次</b>：
 * 在目标原地开一个<b>持续 0.2 秒（{@link #activeTime} = 12 tick）的窃取力场</b>，
 * 期间进入范围的敌方子弹会被改成<b>施加方</b>的队伍 —— 也就是把对方的弹幕偷过来打他自己。
 * （一次结算只在当帧扫一遍的话，飞行中的子弹很容易正好卡在两帧之间漏掉；开成 0.2 秒的窗口后，
 * 这一点时间里穿过范围的子弹都会被卷进来。）
 * <p>
 * 结算半径（世界单位）= {@code 目标碰撞体积 × hitSizeMul + 层数 × tilesPerStack 格}：
 * <ul>
 *   <li>2×2 单位（hitSize = 16px = 2 格）叠满 5 层 ⇒ 2×1.25 + 5×0.5 = 5 格，与需求示例一致；</li>
 *   <li>半径按<b>消耗前的层数</b>算，所以第 1 次结算（5 层）就是最大范围，之后逐次收小；</li>
 *   <li>建筑按占地格数当作碰撞体积（{@link #targetSize} 对建筑返回 block.size × 8）。</li>
 * </ul>
 * 只偷「目标自己队伍」的子弹：其它敌对阵营的流弹不动，避免一次结算把全场的弹幕都卷进来。
 * 被偷走的子弹只改 {@code team}（命中判定看的就是它），{@code owner} 保留 ——
 * 部分弹种（导弹类）会在 {@code update} 里读 owner，清掉容易踩空。
 * <p>
 * 建筑也能被窃取（它同样有队伍、也有附近的敌方子弹），只是没有状态系统，所以只走层数表。
 * <p>
 * <b>为什么这里没有 {@code Vars.net.client()} 守卫：</b>子弹是双端各自模拟的 —— 位置、队伍都
 * <b>不走同步包</b>，服务端改了 {@code bullet.team} 客户端并不知道。如果只在服务端转换，
 * 客户端会继续把那些子弹画成敌方的、继续播「命中自家单位」的爆炸/跳字，画面和实际完全对不上。
 * 所以本效果和另外 9 个效果一样双端都跑（层数表、扩散圈本来就是各端自己的表现状态）。
 * 守卫只该加在「必须服务端裁决、客户端根本算不出来」的地方：随机抽奖见 {@code RaenMarkStatus.update}，
 * 电力效率见 {@code RaenApplyBlock.effectiveEnergy()}。
 */
public class RaenEffectQQ extends RaenEffectBase {

    /** 子弹标签名：唯一，定下后不要改，否则旧存档/其它方块的标签会失效 */
    public static final String ID = "raenqqSteal";
    public static final RaenEffectQQ INSTANCE;

    static {
        INSTANCE = new RaenEffectQQ();
        register(INSTANCE);          // ★ 必须，注册进全局分发
    }

    // ==================== 可调参数 ====================
    /** 结算间隔（tick）：75 = 1.25 秒，每次消耗 1 层 */
    public float interval = 75f;
    /** 层数上限（叠满 = 最大窃取范围） */
    public int maxStacks = 5;
    /** 目标碰撞体积的倍率：1.25 → 2×2 单位算 2.5 格 */
    public float hitSizeMul = 1.25f;
    /** 每层追加的半径（格）：0.5 → 5 层 +2.5 格 */
    public float tilesPerStack = 0.5f;
    /** 层数文字缩放（和其它效果保持一致，不挡视线） */
    public float textScale = 0.25f;
    /** 每次结算开出的「窃取力场」持续时间（tick）：12 = 0.2 秒 */
    public float activeTime = 12f;
    /** 主题色（淡紫） */
    public Color color = Color.valueOf("C8A2FF");

    private final RaenEffectText text;

    private float timer = 0f;
    /** 各目标的施加方队伍（结算时决定「把子弹偷给谁」） */
    private final ObjectMap<Healthc, Team> teams = new ObjectMap<>();
    /** 复用：本次要结算的目标，避免每次 new */
    private final Seq<Healthc> snapshot = new Seq<>();
    /** 正在生效的窃取力场：持续时间结束后才移出 */
    private final Seq<Field> fields = new Seq<>();

    /** 一次结算开出的力场：在 {@link RaenEffectQQ#activeTime} 内持续把进入范围的敌方子弹改成施加方 */
    private static class Field {
        float x, y, radius, life;
        Team stealTeam, victimTeam;
    }

    public RaenEffectQQ() {
        text = RaenEffectText.key("raen.tag.qq.name", "C8A2FF", this::describe);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public RaenEffectText text() {
        return text;
    }

    /** 清层时一并清掉施加方记录，避免残留 */
    @Override
    public void clearLayer(Healthc target) {
        super.clearLayer(target);
        if (target != null) teams.remove(target);
    }

    // ==================== 命中时 ====================

    @Override
    protected void onHit() {
        if (ctxTarget == null || !valid(ctxTarget)) return;

        // 不给施加方自己人叠层：否则等于把自己的子弹「偷」回来，纯浪费
        if (ctxTeam != null && teamOf(ctxTarget) == ctxTeam) return;

        int cur = layer(ctxTarget);
        if (cur >= maxStacks) return;

        addLayer(ctxTarget, Math.min(Math.max(1, ctxStacks), maxStacks - cur));

        // 记录施加方：结算时要把子弹改成这个队伍
        if (ctxTeam != null) teams.put(ctxTarget, ctxTeam);
    }

    // ==================== 持续结算 ====================

    @Override
    public void onTick(float delta) {
        // ① 到点就结算（会开出新的力场）
        if (layers.size == 0) {
            timer = 0f;
        } else {
            timer += delta;
            if (timer >= interval) {
                timer = 0f;
                settle();
            }
        }

        // ② 力场推进：即使层数已经清空，已经开出来的力场也要走完剩下的 0.2 秒
        tickFields(delta);
    }

    /** 结算一次：每个带层数的目标消耗 1 层，并在原地开一个力场 */
    private void settle() {
        // ★ 先快照：结算过程中可能有人死亡、有人被重新叠层
        snapshot.clear();
        for (ObjectMap.Entry<Healthc, Integer> entry : layers) {
            snapshot.add(entry.key);
        }

        for (int i = 0; i < snapshot.size; i++) {
            Healthc target = snapshot.get(i);
            if (target == null) continue;

            int stacks = layer(target);
            if (target.dead() || stacks <= 0) {
                clearLayer(target);
                continue;
            }

            Team stealTeam = teams.get(target);
            if (stealTeam == null) {
                // 例如被别的代码直接 addLayer 进来的目标：不知道偷给谁，清掉避免永不过期
                clearLayer(target);
                continue;
            }

            // 半径按「消耗前」的层数算：叠满 5 层时第一次结算就是最大范围
            addField(target.x(), target.y(), stealRadius(target, stacks), stealTeam, teamOf(target));

            // 消耗 1 层（最后一层用完就整体清掉，连同 teams 记录）
            if (stacks <= 1) clearLayer(target);
            else setLayer(target, stacks - 1);
        }
    }

    /**
     * 本次结算的窃取半径（世界单位）。
     * <p>
     * 公式：{@code 目标碰撞体积 × hitSizeMul + 层数 × tilesPerStack 格}。
     * 2×2 单位叠满 5 层 = 16×1.25 + 5×0.5×8 = 20 + 20 = 40px = 5 格。
     */
    public float stealRadius(Healthc target, int stacks) {
        if (target == null) return 0f;
        return targetSize(target) * hitSizeMul + Math.max(0, stacks) * tilesPerStack * 8f;
    }

    /**
     * 开一个窃取力场。半径、双方队伍都在开出来的瞬间锁定，
     * 之后 {@link #activeTime} 个 tick 内持续生效（层数再变、目标再移动都不影响这个力场）。
     */
    private void addField(float x, float y, float radius, Team stealTeam, Team victimTeam) {
        if (stealTeam == null || victimTeam == null || victimTeam == stealTeam || radius <= 0f) return;

        Field field = new Field();
        field.x = x;
        field.y = y;
        field.radius = radius;
        field.stealTeam = stealTeam;
        field.victimTeam = victimTeam;
        field.life = activeTime;
        fields.add(field);
    }

    /** 力场推进：每个 tick 扫一次范围（已经偷过来的子弹队伍变了，天然不会被重复算） */
    private void tickFields(float delta) {
        if (fields.size == 0) return;

        for (int i = fields.size - 1; i >= 0; i--) {
            Field field = fields.get(i);
            // 先转换再倒计时：life 从 12 起步，正好覆盖 12 个 tick
            convertInField(field);
            field.life -= delta;
            if (field.life <= 0f) fields.remove(i);
        }
    }

    /**
     * 把力场范围内「属于目标那一方」的子弹改成 {@code stealTeam}。
     * <p>
     * 只动 {@code bullet.team}：Mindustry 的命中判定（{@code BulletCollision}）与导弹类
     * 的寻敌（{@code Units.closestEnemy(b.team, ...)}）读的都是它，改完子弹立刻反过来打原主。
     *
     * @return 本次实际转换的子弹数
     */
    private int convertInField(Field field) {
        if (field == null || field.radius <= 0f) return 0;

        final float r2 = field.radius * field.radius;
        final int[] count = {0};

        Groups.bullet.intersect(field.x - field.radius, field.y - field.radius,
                field.radius * 2f, field.radius * 2f, bullet -> {
                    if (bullet == null || bullet.team != field.victimTeam) return;
                    if (bullet.dst2(field.x, field.y) > r2) return;
                    bullet.team = field.stealTeam;
                    count[0]++;
                });

        return count[0];
    }

    // ==================== 视觉 ====================

    @Override
    public void onDraw() {
        // 层数文字（槽位 4：1 积焰 / 2 电荷 / 3 中毒 已占用）
        if (layers.size > 0) {
            for (ObjectMap.Entry<Healthc, Integer> entry : layers) {
                Healthc target = entry.key;
                int stacks = entry.value == null ? 0 : entry.value;
                if (target == null || target.dead() || stacks <= 0) continue;

                tmpColor.set(color);
                tmpColor.a = 0.9f;
                drawStacks(target, 4, String.valueOf(stacks), textScale, tmpColor);
            }
        }

        // 力场圈：从 35% 半径扩到 100%，同时淡出（画的就是真实生效范围）
        if (fields.size > 0) {
            Draw.z(Layer.effect);
            Lines.stroke(2f);
            for (int i = 0; i < fields.size; i++) {
                Field field = fields.get(i);
                float progress = 1f - field.life / Math.max(activeTime, 1f);   // 0 → 1
                Draw.color(color.r, color.g, color.b, (1f - progress) * 0.8f);
                Lines.circle(field.x, field.y, field.radius * (0.35f + 0.65f * progress));
            }
            Draw.reset();
        }
    }

    // ==================== 目标被摧毁 / 世界重置 ====================

    @Override
    public void onDeath(Healthc target) {
        if (target != null) teams.remove(target);
        super.onDeath(target);       // ★ 父类负责清层
    }

    @Override
    public void onReset() {
        timer = 0f;
        teams.clear();
        snapshot.clear();
        fields.clear();
    }

    // ==================== 详情页文本 ====================

    public String describe() {
        return Core.bundle.format("raen.tag.qq.title", text.color) + "\n" +
                Core.bundle.format("raen.tag.qq.l1", maxStacks) + "\n" +
                Core.bundle.format("raen.tag.qq.l2", num(interval / 60f)) + "\n" +
                "  · " + Core.bundle.format("raen.tag.qq.l3",
                num(hitSizeMul), num(tilesPerStack), num(activeTime / 60f)) + "\n" +
                "  · " + Core.bundle.format("raen.tag.qq.l4", maxStacks,
                num(2f * hitSizeMul + maxStacks * tilesPerStack)) + "\n" +
                Core.bundle.get("raen.tag.qq.l5");
    }
}
