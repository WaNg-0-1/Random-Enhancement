package raen.Enemy.StatusEffectCore;

import arc.Events;
import arc.math.Mathf;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Fx;
import mindustry.game.EventType;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;
import raen.Bullet.RaenEffectBase;
import raen.Enemy.RaenStatusDriver;

/**
 * 自爆：携带本效果的单位死亡时，在原地炸一圈范围伤害，并在爆炸范围内撒出动能导弹。
 *
 * <p>导弹复用 {@link KineticBulletType}：负 drag + accel 越飞越快，伤害随实时速度重写；
 * 自爆档把最低倍率设为 0.5（出生时半伤），最高 2.5，射程与追踪范围都是 40 格。
 */
public class SelfDestructEffect extends StatusEffect {

    /** 所有实例，按强度从低到高保存（死亡时取身上最强的一档）。 */
    private static final Seq<SelfDestructEffect> instances = new Seq<>();

    /** 范围伤害 = 单位最大生命 × 该比例（5% / 10% / 15%）。 */
    public float blastHealthPercent = 0.05f;
    /** 爆炸半径 = 单位碰撞体积 × 该倍数 + 格数加成 × 8。 */
    public float radiusHitSizeMul = 1.5f;
    /** 爆炸半径的额外格数（2 / 4 / 6）。 */
    public float radiusTilesBonus = 2f;
    /** 导弹数量（3 / 6 / 9）。 */
    public int missileCount = 3;
    /** 每枚导弹的基础伤害 = 单位最大生命 × 该比例（1%）。 */
    public float missileDamagePercent = 0.01f;
    /** 导弹最低伤害倍率（出生时）。 */
    public float minMultiplier = 0.5f;
    /** 导弹最高伤害倍率。 */
    public float maxMultiplier = 2.5f;
    /** 导弹射程（格）。 */
    public float rangeTiles = 40f;
    /** 导弹追踪范围（格）。 */
    public float homingTiles = 40f;
    /** 导弹初速（世界单位/tick）。 */
    public float missileSpeed = 1f;
    /** 导弹存活时长（tick）。 */
    public float missileLifetime = 120f;
    /** 导弹负 drag。 */
    public float missileDrag = -0.006f;
    /** 导弹落点在爆炸半径内的最小径向比例。 */
    public float spawnRadiusMinFraction = 0.35f;

    public SelfDestructEffect(String name, float blastHealthPercent, float radiusHitSizeMul,
                              float radiusTilesBonus, int missileCount) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.blastHealthPercent = blastHealthPercent;
        this.radiusHitSizeMul = radiusHitSizeMul;
        this.radiusTilesBonus = radiusTilesBonus;
        this.missileCount = missileCount;
        instances.add(this);
    }

    /** 在 raenMod.init() 里调用一次：单位死亡时结算自爆。 */
    public static void registerEvents() {
        Events.on(EventType.UnitDestroyEvent.class, event -> {
            Unit dead = event.unit;
            if (dead == null || dead.team == null) return;

            SelfDestructEffect best = null;
            for (SelfDestructEffect fx : instances) {
                if (RaenStatusDriver.getDuration(dead, fx) <= 0f) continue;
                if (best == null || fx.blastHealthPercent > best.blastHealthPercent) best = fx;
            }
            if (best != null) best.detonate(dead);
        });
    }

    private void detonate(Unit dead) {
        if (Vars.net.client()) return;

        float maxHealth = dead.maxHealth();
        if (Float.isNaN(maxHealth) || maxHealth <= 0f) return;

        float x = dead.x(), y = dead.y();
        float radius = Math.max(1f, dead.hitSize) * radiusHitSizeMul + radiusTilesBonus * Vars.tilesize;
        float blastDamage = maxHealth * blastHealthPercent;

        // 范围伤害：敌人（含建筑）都吃，死者自己排除。
        RaenEffectBase.areaDamage(dead.team, x, y, radius, blastDamage, dead, true);

        KineticBulletType type = new KineticBulletType(maxHealth * missileDamagePercent,
                maxMultiplier, missileSpeed, rangeTiles, missileLifetime, missileDrag);
        type.minDamageMultiplier = minMultiplier;
        type.homingRange = homingTiles * Vars.tilesize;

        int count = Math.max(1, missileCount);
        float offset = Mathf.random(360f);
        float step = 360f / count;
        for (int i = 0; i < count; i++) {
            float angle = offset + step * i;
            float dist = radius * Mathf.random(spawnRadiusMinFraction, 1f);
            type.create(dead, dead.team,
                    x + Mathf.cosDeg(angle) * dist,
                    y + Mathf.sinDeg(angle) * dist,
                    angle);
        }
        Fx.blastExplosion.at(x, y);
    }
}
