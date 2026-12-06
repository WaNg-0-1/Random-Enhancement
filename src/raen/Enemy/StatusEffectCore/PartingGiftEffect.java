package raen.Enemy.StatusEffectCore;

import arc.Events;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Fx;
import mindustry.game.EventType;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;
import raen.Enemy.RaenStatusDriver;

/**
 * 临别赠礼：携带者死亡时，把「自身最大生命的一部分」送给范围内已损失生命最多的己方单位。
 *
 * <p>档位（低 / 中 / 高）：
 * <ul>
 *   <li>范围 14 / 22 / 30 格；</li>
 *   <li>赠予量 = 自身最大生命 × 15% / 30% / 45%；</li>
 *   <li>单个目标的治疗上限 = 目标最大生命 × 15% / 25% / 35%；</li>
 *   <li>单个目标的护盾上限 = 目标最大生命 × 15% / 25% / 35%。</li>
 * </ul>
 *
 * <p>结算顺序：先按「已损失生命最多」挑目标（并列时取更近的），然后优先补血、血满转盾；
 * 治疗量不超过目标血量上限的缺口，护盾量不超过目标最大生命。
 *
 * <p>死亡判定走 {@code UnitDestroyEvent} + {@link RaenStatusDriver#getDuration}，
 * 这样「免疫了本模组全部状态」的单位也能正常触发（同 {@link SelfDestructEffect}）。
 */
public class PartingGiftEffect extends StatusEffect {

    /** 所有实例，按赠予比例从低到高保存（死亡时取身上最强的一档）。 */
    private static final Seq<PartingGiftEffect> instances = new Seq<>();

    /** 生效半径（格）：14 / 22 / 30。 */
    public float rangeTiles = 14f;
    /** 赠予量 = 自身最大生命 × 该比例：15% / 30% / 45%。 */
    public float grantRatio = 0.15f;
    /** 治疗上限 = 目标最大生命 × 该比例：15% / 25% / 35%。 */
    public float healCapRatio = 0.15f;
    /** 护盾上限 = 目标最大生命 × 该比例：15% / 25% / 35%。 */
    public float shieldCapRatio = 0.15f;

    public PartingGiftEffect(String name, float rangeTiles, float grantRatio,
                             float healCapRatio, float shieldCapRatio) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.rangeTiles = rangeTiles;
        this.grantRatio = grantRatio;
        this.healCapRatio = healCapRatio;
        this.shieldCapRatio = shieldCapRatio;
        instances.add(this);
    }

    /** 在 raenMod.init() 里调用一次：单位死亡时结算赠礼。 */
    public static void registerEvents() {
        Events.on(EventType.UnitDestroyEvent.class, event -> {
            Unit dead = event.unit;
            if (dead == null || dead.team == null) return;

            PartingGiftEffect best = null;
            for (PartingGiftEffect fx : instances) {
                if (RaenStatusDriver.getDuration(dead, fx) <= 0f) continue;
                if (best == null || fx.grantRatio > best.grantRatio) best = fx;
            }
            if (best != null) best.give(dead);
        });
    }

    private void give(Unit dead) {
        if (Vars.net.client()) return;

        float maxHealth = dead.maxHealth();
        if (Float.isNaN(maxHealth) || maxHealth <= 0f) return;

        Unit target = findTarget(dead);
        if (target == null) return;

        float budget = maxHealth * grantRatio;
        float healCap = target.maxHealth * healCapRatio;
        float shieldCap = target.maxHealth * shieldCapRatio;

        // 先补血：不超过缺口，也不超过治疗上限
        float missing = Math.max(target.maxHealth - target.health, 0f);
        float toHealth = Math.min(Math.min(missing, healCap), budget);
        if (toHealth > 0f) target.heal(toHealth);

        // 血满（或治疗额度用完）→ 剩下的转护盾，不超过护盾上限与护盾上限空间
        float rest = budget - toHealth;
        float addedShield = 0f;
        if (rest > 0f) {
            float room = Math.max(target.maxHealth - target.shield, 0f);
            addedShield = Math.min(Math.min(rest, shieldCap), room);
            if (addedShield > 0f) target.shield += addedShield;
        }

        if (toHealth > 0f || addedShield > 0f) {
            Fx.heal.at(target.x, target.y);
            Fx.healWave.at(target.x, target.y);
        }
    }

    /** 范围内「已损失生命最多」的己方单位；并列时取更近的。 */
    private Unit findTarget(Unit dead) {
        float range = rangeTiles * Vars.tilesize;
        float range2 = range * range;
        float dx = dead.x(), dy = dead.y();

        Unit best = null;
        float bestLost = -1f;
        float bestDist2 = 0f;

        for (Unit unit : Groups.unit) {
            if (unit == null || unit == dead || unit.dead() || !unit.isValid()) continue;
            if (unit.team != dead.team) continue;

            float dist2 = unit.dst2(dx, dy);
            if (dist2 > range2) continue;

            float lost = unit.maxHealth - unit.health;
            if (lost > bestLost + 1e-4f
                || (Math.abs(lost - bestLost) <= 1e-4f && (best == null || dist2 < bestDist2))) {
                best = unit;
                bestLost = lost;
                bestDist2 = dist2;
            }
        }
        return best;
    }
}
