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
 * 回溯：每 5 秒把当前生命记一笔；在这笔记录的「有效期」内，生命一旦跌破快照的 10% / 25% / 40%
 * （即损失超过 90% / 75% / 60%），立刻把生命拉回快照的 60% / 70% / 80%，然后重新开始记录。
 *
 * <p>档位（低 / 中 / 高）：
 * <ul>
 *   <li>触发线：剩余 &lt; 快照的 10% / 25% / 40%；</li>
 *   <li>回溯到：快照的 60% / 70% / 80%（不超过最大生命）。</li>
 * </ul>
 *
 * <p>机制上只看「记录值」而不看最大值，所以被削过血（快照本身就低）的单位同样按比例生效；
 * 每回溯一次就把计时器清零、用回溯后的血量当新快照，因此两次回溯至少间隔 5 秒，
 * 不会出现「一直被打就一直在同一窗口里反复回血」。
 */
public class RewindEffect extends StatusEffect {

    /** 记录间隔：5 秒（60 tick/秒）。 */
    public static final float INTERVAL = 60f * 5f;

    /** 所有实例：世界加载时清空按单位 id 记录的运行时状态（id 会重用）。 */
    private static final Seq<RewindEffect> instances = new Seq<>();

    /** 触发线：剩余生命 / 快照生命 低于该比例就回溯（10% / 25% / 40%）。 */
    public float triggerRatio = 0.10f;
    /** 回溯到：快照生命 × 该比例（60% / 70% / 80%）。 */
    public float restoreRatio = 0.60f;

    /** 每个单位的记录：快照生命 + 计时器。 */
    private final IntMap<State> states = new IntMap<>();

    private static class State {
        float snapshot;
        float timer;
    }

    public RewindEffect(String name, float triggerRatio, float restoreRatio) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.triggerRatio = triggerRatio;
        this.restoreRatio = restoreRatio;
        instances.add(this);
    }

    /** 清空所有实例按单位 id 记录的快照（世界加载时调用）。 */
    public static void clearAll() {
        for (RewindEffect effect : instances) {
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
            // 第一次只建立基线，避免「刚挂上就把当前血量当成已损失」。
            st = new State();
            st.snapshot = unit.health;
            st.timer = 0f;
            states.put(unit.id, st);
            return;
        }

        st.timer += Time.delta;
        if (st.timer >= INTERVAL) {
            st.timer %= INTERVAL;
            st.snapshot = unit.health;
        }

        if (st.snapshot <= 0f) return;
        // 没跌破触发线：继续攒计时
        if (unit.health >= st.snapshot * triggerRatio) return;

        float target = Math.min(st.snapshot * restoreRatio, unit.maxHealth);
        if (target <= unit.health) return;

        unit.heal(target - unit.health);

        // 回溯完重新开始记录：用回溯后的血量当新快照，两次回溯至少间隔 5 秒。
        st.snapshot = unit.health;
        st.timer = 0f;

        Fx.heal.at(unit.x, unit.y);
        Fx.healWave.at(unit.x, unit.y);
    }

    @Override
    public void onRemoved(Unit unit) {
        super.onRemoved(unit);
        if (unit != null) states.remove(unit.id);
    }
}
