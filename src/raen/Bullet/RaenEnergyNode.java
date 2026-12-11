package raen.Bullet;

import arc.Events;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Angles;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Fx;
import mindustry.game.EventType;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.graphics.Layer;
import mindustry.world.blocks.ConstructBlock;

import static mindustry.Vars.indexer;

/**
 * 能量点（放电性 D 的命中产物）。
 * <p>
 * 命中时按 {@code D/5}（封顶 100%）概率在目标「碰撞体积 + {@code energyNodeRadiusTiles} 格」范围内、
 * <b>x/y 均为整数</b>（四舍五入）的位置
 * 生成一个能量点（见 {@code RaenItemHit.spawnEnergyNode}）；<b>不会与已有能量点重叠</b>
 * （距离小于 {@link #minSpacing} 就重试，重试完没空位就这次不生成）。能量点存在 {@link #lifeSeconds}（10 秒），
 * 到期时向<b>最近的另一个能量点</b>放电：绘制闪电并沿连线对敌方单位 / 建筑造成
 * {@code 10 × D} 伤害；被连接的那个点会在 {@link #chainDelay}（0.5 秒）后接着放电，形成链式扩散。
 * <p>
 * 没有另一个能量点时只熄灭、不放电。队列/列表是纯静态的，随 {@code Trigger.update} 推进、
 * {@code Trigger.draw} 绘制，换图时清空。
 */
public final class RaenEnergyNode {

    /** 能量点存在时间（秒） */
    public static float lifeSeconds = 10f;
    /** 被连接后多久接着放电（秒） */
    public static float chainDelay = 0.5f;
    /** 放电伤害 = D × 该值 */
    public static float damagePerD = 10f;
    /** 伤害判定宽度（世界单位，从连线中心算起） */
    public static float beamWidth = 6f;
    /** 同时存在的能量点上限，超过就丢最早的那个 */
    public static int maxNodes = 256;
    /** 两个能量点之间的最小间距（世界单位）：小于它就算重叠，不再生成（12 = 1.5 格，光点圈不会互相压住） */
    public static float minSpacing = 12f;
    /** 在范围内找空位的最大重试次数 */
    public static int spawnAttempts = 8;
    /**
     * 两道闪电之间的最小间隔（tick）：2 = 约 1/30 秒。
     * <p>
     * ★ 同一批生成的节点寿命相同，会在同一帧一起到期；如果每个都当场画一道闪电，
     * 屏幕上就会出现一堆互相叠住的白色闪电（看起来像“重复绘制”）。这里强制串行，
     * 每帧最多放一道，其余的下一帧再放。
     */
    public static float zapStagger = 2f;
    /** 主题色（和「电荷」一致的淡蓝） */
    public static final Color color = Color.valueOf("4DA6FF");

    private static final Seq<Node> nodes = new Seq<>();
    private static boolean registered = false;
    /** 距离下一道闪电还要等的 tick */
    private static float zapCooldown = 0f;

    private static class Node {
        float x, y;
        /** 剩余 tick */
        float life;
        Team team;
        /** 生成它的那发子弹记录的放电性 */
        float d;
    }

    private RaenEnergyNode() {
    }

    /** 注册全局 tick / 绘制（可重复调用） */
    public static void init() {
        if (registered) return;
        registered = true;
        Events.run(EventType.Trigger.update, RaenEnergyNode::update);
        Events.run(EventType.Trigger.draw, RaenEnergyNode::draw);
        Events.on(EventType.WorldLoadEvent.class, e -> clear());
    }

    /**
     * 在圆内随机取一个<b>整数坐标</b>生成能量点，且不会与已有能量点重叠
     * （距离小于 {@link #minSpacing} 视为重叠，会重试；重试完仍没空位就放弃）。
     *
     * @return 是否真的生成了
     */
    public static boolean spawnInRadius(float cx, float cy, float radius, Team team, float d) {
        if (d <= 0f || radius <= 0f) return false;

        for (int i = 0; i < Math.max(1, spawnAttempts); i++) {
            float angle = Mathf.random(360f);
            float dist = Mathf.random(radius);
            float x = Math.round(cx + Angles.trnsx(angle, dist));
            float y = Math.round(cy + Angles.trnsy(angle, dist));

            if (occupied(x, y)) continue;
            spawn(x, y, team, d);
            return true;
        }
        return false;
    }

    /** 生成一个能量点（坐标会被取整）；与已有能量点重叠时直接放弃 */
    public static void spawn(float x, float y, Team team, float d) {
        init();
        if (d <= 0f) return;

        float px = Math.round(x), py = Math.round(y);
        if (occupied(px, py)) return;

        while (nodes.size >= Math.max(1, maxNodes)) {
            nodes.remove(0);
        }

        Node node = new Node();
        node.x = px;
        node.y = py;
        node.life = lifeSeconds * 60f;
        node.team = team;
        node.d = d;
        nodes.add(node);
    }

    /** 该位置是否已经被别的能量点占了（距离 &lt; {@link #minSpacing} 就算重叠） */
    private static boolean occupied(float x, float y) {
        float min2 = minSpacing * minSpacing;
        for (int i = 0; i < nodes.size; i++) {
            Node node = nodes.get(i);
            if (Mathf.dst2(node.x, node.y, x, y) < min2) return true;
        }
        return false;
    }

    public static void clear() {
        nodes.clear();
        zapCooldown = 0f;
    }

    // ==================== 推进 ====================

    private static void update() {
        if (Vars.state == null || !Vars.state.isGame() || Vars.state.isPaused()) return;

        float delta = Time.delta;
        if (delta <= 0f) return;

        if (zapCooldown > 0f) zapCooldown -= delta;

        // ① 先统一扣寿命：后面的串行放电只处理「已到期」的点，不改变计时
        for (int i = 0; i < nodes.size; i++) {
            nodes.get(i).life -= delta;
        }

        // ② 再逐个放电：一帧最多一道（zapStagger 间隔），避免同一批节点同时到期时闪电叠成一团
        for (int i = nodes.size - 1; i >= 0; i--) {
            Node node = nodes.get(i);
            if (node.life > 0f) continue;
            if (zapCooldown > 0f) break;      // 还在间隔里，下一帧再处理（节点留着）

            nodes.remove(i);
            zap(node);
            zapCooldown = Math.max(0f, zapStagger);
        }
    }

    /** 向最近的另一个能量点放电；没有别的点就直接熄灭 */
    private static void zap(Node from) {
        Node nearest = null;
        float best = Float.MAX_VALUE;

        for (int i = 0; i < nodes.size; i++) {
            Node other = nodes.get(i);
            float dst = Mathf.dst(from.x, from.y, other.x, other.y);
            if (dst < best) {
                best = dst;
                nearest = other;
            }
        }

        if (nearest == null) return;

        // 视觉：一条闪电（链式闪电特效），到最近点。
        // ★ 必须每次 new 一个 Vec2：Effect 会把 data 存下来，之后 20 帧都在读它；
        //   复用同一个 Vec2 会让之前还没播完的闪电一起改指向最后一个目标（表现为“闪电重复/糊成一团”）。
        Fx.chainLightning.at(from.x, from.y, 0f, color, new Vec2(nearest.x, nearest.y));

        // 伤害：沿连线，所有敌方单位 / 建筑各吃一次 10 × D
        damageAlong(from.x, from.y, nearest.x, nearest.y, from.team, from.d * damagePerD);

        // 被连接的点 0.5 秒后接着放电（本来就更早到期的就不延后）
        nearest.life = Math.min(nearest.life, chainDelay * 60f);
    }

    private static void damageAlong(float x1, float y1, float x2, float y2, Team team, float damage) {
        if (damage <= 0f || team == null) return;

        float minX = Math.min(x1, x2) - beamWidth, maxX = Math.max(x1, x2) + beamWidth;
        float minY = Math.min(y1, y2) - beamWidth, maxY = Math.max(y1, y2) + beamWidth;

        Groups.unit.intersect(minX, minY, maxX - minX, maxY - minY, unit -> {
            if (unit == null || !unit.isValid() || unit.team == team) return;
            if (distToSegment(unit.x, unit.y, x1, y1, x2, y2) > beamWidth + unit.hitSize / 2f) return;
            unit.damage(damage);
        });

        if (indexer == null) return;
        indexer.allBuildings(x1, y1, Math.max(beamWidth, Mathf.dst(x1, y1, x2, y2)) + beamWidth, build -> {
            if (build == null || !build.isValid() || build.team == team) return;
            if (build.block instanceof ConstructBlock) return;
            if (distToSegment(build.x, build.y, x1, y1, x2, y2) > beamWidth + build.block.size * 4f) return;
            build.damage(damage);
        });
    }

    /** 点到线段的最短距离 */
    private static float distToSegment(float px, float py, float x1, float y1, float x2, float y2) {
        float dx = x2 - x1, dy = y2 - y1;
        float len2 = dx * dx + dy * dy;
        if (len2 <= 0.0001f) return Mathf.dst(px, py, x1, y1);

        float t = Mathf.clamp(((px - x1) * dx + (py - y1) * dy) / len2, 0f, 1f);
        return Mathf.dst(px, py, x1 + dx * t, y1 + dy * t);
    }

    // ==================== 绘制 ====================

    private static void draw() {
        if (nodes.size == 0) return;

        Draw.z(Layer.effect);
        for (int i = 0; i < nodes.size; i++) {
            Node node = nodes.get(i);
            float pulse = 0.55f + 0.35f * Mathf.sin(Time.time * 0.08f + i);

            Draw.color(color, pulse);
            Fill.circle(node.x, node.y, 3.2f);

            Lines.stroke(1.4f);
            Draw.alpha(pulse * 0.7f);
            Lines.circle(node.x, node.y, 6.5f);
        }
        Draw.reset();
    }
}
