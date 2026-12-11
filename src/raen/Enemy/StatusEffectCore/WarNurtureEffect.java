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
 * 养战：久不接战则养伤——非开火状态累计超过 {@link #IDLE_SECONDS} 秒后，每秒回一次血。
 *
 * <p>每次恢复量 = 自身最大生命 × {@link #maxHealthRatio} + 已损失生命 × {@link #lostRatio}：
 * <ul>
 *   <li>低级 0.5% 最大生命 + 1% 已损失生命；</li>
 *   <li>中级 0.75% + 2%；</li>
 *   <li>高级 1% + 3%。</li>
 * </ul>
 *
 * <p>期间一旦开火，累计的「非开火时长」与 1 秒结算计时全部清零，立刻停止恢复；
 * 必须再次停火满 10 秒才会重新开始。<b>只补生命</b>，不转护盾。
 */
public class WarNurtureEffect extends StatusEffect {

    /** 需要连续非开火多久才开始回血：10 秒（60 tick/秒）。 */
    public static final float IDLE_SECONDS = 10f;
    /** 回血结算间隔：1 秒。 */
    public static final float HEAL_INTERVAL = 60f;

    /** 每秒恢复「自身最大生命」的比例：0.5% / 0.75% / 1%。 */
    public float maxHealthRatio = 0.005f;
    /** 每秒恢复「已损失生命」的比例：1% / 2% / 3%。 */
    public float lostRatio = 0.01f;

    /** 所有实例：世界加载时清空按单位 id 记录的运行时状态（id 会重用）。 */
    private static final Seq<WarNurtureEffect> instances = new Seq<>();

    /** 每个单位的状态：非开火累计时长、1 秒结算计时。 */
    private final IntMap<State> states = new IntMap<>();

    private static class State {
        float idle;
        float timer;
    }

    public WarNurtureEffect(String name, float maxHealthRatio, float lostRatio) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.maxHealthRatio = maxHealthRatio;
        this.lostRatio = lostRatio;
        instances.add(this);
    }

    /** 清空所有实例按单位 id 记录的运行时状态（世界加载时调用）。 */
    public static void clearAll() {
        for (WarNurtureEffect effect : instances) {
            effect.states.clear();
        }
    }

    @Override
    public void update(Unit unit, StatusEntry entry) {
        super.update(unit, entry);
        if (Vars.net.client()) return;
        if (unit == null || unit.dead() || !unit.isValid()) {
            if (unit != null) states.remove(unit.id);
            return;
        }

        State st = states.get(unit.id);
        if (st == null) {
            st = new State();
            states.put(unit.id, st);
        }

        // 开火：累计时长与结算计时都清零，恢复立刻失效
        if (unit.isShooting) {
            st.idle = 0f;
            st.timer = 0f;
            return;
        }

        st.idle += Time.delta;
        if (st.idle < IDLE_SECONDS * 60f) return;

        st.timer += Time.delta;
        if (st.timer < HEAL_INTERVAL) return;
        st.timer %= HEAL_INTERVAL;

        float missing = Math.max(unit.maxHealth - unit.health, 0f);
        if (missing <= 0f) return;

        float amount = unit.maxHealth * maxHealthRatio + missing * lostRatio;
        float heal = Math.min(amount, missing);
        if (heal > 0f) {
            unit.heal(heal);
            Fx.heal.at(unit.x, unit.y);
        }
    }

    @Override
    public void onRemoved(Unit unit) {
        super.onRemoved(unit);
        if (unit != null) states.remove(unit.id);
    }
}
