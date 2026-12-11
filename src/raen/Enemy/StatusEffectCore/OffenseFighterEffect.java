package raen.Enemy.StatusEffectCore;

import arc.struct.IntMap;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.Vars;
import mindustry.content.Fx;
import mindustry.entities.units.StatusEntry;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;

/**
 * 进攻·战斗者：持续开火时按「已开火时长」给自己回血。
 *
 * <p>每 {@link #INTERVAL}（0.1 秒 = 6 tick）结算一次，单次恢复量
 * = {@code healPerSecondAtTen} × (已开火秒数 / 10)，并封顶 {@link #maxHealPerTick}：
 * <ul>
 *   <li>低级 0.75 × 秒数/10，单次上限 150；</li>
 *   <li>中级 1.00 × 秒数/10，单次上限 300；</li>
 *   <li>高级 1.25 × 秒数/10，单次上限 600。</li>
 * </ul>
 *
 * <p><b>不溢出回盾</b>：只补生命，超出生命上限的部分直接丢弃（与「血满转盾」那批效果相反）。
 * 停火立刻清零（开火时长与 0.1 秒计时都归零），下次开火重新从 0 涨。
 *
 * <p>K 值只按「本次开火累计时长」算，不看最大生命，所以小单位与大单位同比例；
 * 若需要按最大生命缩放，改 {@link #healPerSecondAtTen} 的语义即可。
 */
public class OffenseFighterEffect extends StatusEffect {

    /** 结算间隔：0.1 秒（6 tick）。 */
    public static final float INTERVAL = 6f;

    /** 开火 10 秒时的「每 0.1 秒」恢复量：0.75 / 1 / 1.25。 */
    public float healPerTickAtTen = 0.75f;
    /** 单次恢复上限：150 / 300 / 600。 */
    public float maxHealPerTick = 150f;

    /** 所有实例：世界加载时清空按单位 id 记录的运行时状态（id 会重用）。 */
    private static final Seq<OffenseFighterEffect> instances = new Seq<>();

    /** 单位 id → 本次开火累计时长（tick）。 */
    private final IntMap<Float> shootTime = new IntMap<>();
    /** 单位 id → 0.1 秒结算计时器。 */
    private final IntMap<Float> timer = new IntMap<>();

    public OffenseFighterEffect(String name, float healPerTickAtTen, float maxHealPerTick) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.healPerTickAtTen = healPerTickAtTen;
        this.maxHealPerTick = maxHealPerTick;
        instances.add(this);
    }

    /** 清空所有实例按单位 id 记录的运行时状态（世界加载时调用）。 */
    public static void clearAll() {
        for (OffenseFighterEffect effect : instances) {
            effect.shootTime.clear();
            effect.timer.clear();
        }
    }

    @Override
    public void update(Unit unit, StatusEntry entry) {
        super.update(unit, entry);
        if (Vars.net.client()) return;
        if (unit == null || unit.dead() || !unit.isValid()) {
            forget(unit);
            return;
        }

        if (!unit.isShooting) {
            // 停火：两个计时都归零，下次开火重新从 0 涨
            shootTime.put(unit.id, 0f);
            timer.put(unit.id, 0f);
            return;
        }

        shootTime.put(unit.id, shootTime.get(unit.id, 0f) + Time.delta);

        float t = timer.get(unit.id, 0f) + Time.delta;
        if (t < INTERVAL) {
            timer.put(unit.id, t);
            return;
        }
        t %= INTERVAL;
        timer.put(unit.id, t);

        float shootSeconds = shootTime.get(unit.id, 0f) / 60f;
        float amount = Math.min(healPerTickAtTen * shootSeconds / 10f, maxHealPerTick);
        if (amount <= 0f) return;

        // 不溢出回盾：只补生命，缺口不足就按缺口补，剩下的丢掉。
        float missing = Math.max(unit.maxHealth - unit.health, 0f);
        float heal = Math.min(amount, missing);
        if (heal > 0f) {
            unit.heal(heal);
            Fx.heal.at(unit.x, unit.y);
        }
    }

    @Override
    public void onRemoved(Unit unit) {
        super.onRemoved(unit);
        forget(unit);
    }

    private void forget(Unit unit) {
        if (unit == null) return;
        shootTime.remove(unit.id);
        timer.remove(unit.id);
    }
}
