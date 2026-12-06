package raen.Enemy.StatusEffectCore;

import arc.struct.IntMap;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.content.Fx;
import mindustry.entities.units.StatusEntry;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;

/**
 * 余烬回响：开火时把「生命 + 护盾」记一笔，停火时再记一笔，把两次差值的绝对值按比例补回来。
 *
 * <p>档位（低 / 中 / 高）：补回差值的 10% / 20% / 30%。
 * 结算时优先回血，血满（或额度用完）才转护盾，护盾总量不超过自身最大生命的 50%
 * （和吞噬 / 共享回复同一套「盾上限」口径：已经高于 50% 就不再给盾）。
 *
 * <p>开火判定用 {@code unit.isShooting}（与浴血 / 进攻 / 行者一致），
 * 所以「一次开火」= 从 {@code isShooting} 变 true 到变 false 的整段。
 * 差值是绝对值：中途被别的效果回血导致总和反而上涨时，也会按上涨量补一次
 * （这是需求原文「差值的绝对值」的口径；若要只认损耗，把 {@code Math.abs} 换成 {@code max(0, 快照-当前)}）。
 */
public class EmberEchoEffect extends StatusEffect {

    /** 所有实例：世界加载时统一清空按单位 id 记录的运行时状态（id 会重用）。 */
    private static final Seq<EmberEchoEffect> instances = new Seq<>();

    /** 补回比例：10% / 20% / 30%。 */
    public float refundRatio = 0.1f;
    /** 护盾总量上限（相对自身最大生命）：50%。 */
    public float shieldCapRatio = 0.5f;

    /** 每个单位的状态：本次开火的快照、是否正在开火。 */
    private final IntMap<State> states = new IntMap<>();

    private static class State {
        float snapshot;
        boolean firing;
    }

    public EmberEchoEffect(String name, float refundRatio) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.refundRatio = refundRatio;
        instances.add(this);
    }

    /** 清空所有实例按单位 id 记录的运行时状态（世界加载时调用）。 */
    public static void clearAll() {
        for (EmberEchoEffect effect : instances) {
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

        float total = unit.health + unit.shield;
        State st = states.get(unit.id);
        if (st == null) {
            // 第一次只建立基线：此刻若已在开火，就从这一帧开始算。
            st = new State();
            st.firing = unit.isShooting;
            st.snapshot = total;
            states.put(unit.id, st);
            return;
        }

        if (unit.isShooting) {
            // 开火开始：记快照（一次开火只记一次）
            if (!st.firing) {
                st.firing = true;
                st.snapshot = total;
            }
            return;
        }

        // 停火：对比两次记录，按差值结算一次
        if (!st.firing) return;
        st.firing = false;

        float diff = Math.abs(total - st.snapshot);
        st.snapshot = total;
        refund(unit, diff * refundRatio);
    }

    @Override
    public void onRemoved(Unit unit) {
        super.onRemoved(unit);
        if (unit != null) states.remove(unit.id);
    }

    /** 优先回血，血满转盾；盾总量不超过最大生命的 50%。 */
    private void refund(Unit unit, float amount) {
        if (amount <= 0f) return;

        float missing = Math.max(unit.maxHealth - unit.health, 0f);
        float toHealth = Math.min(missing, amount);
        if (toHealth > 0f) unit.heal(toHealth);

        float rest = amount - toHealth;
        boolean gaveShield = false;
        if (rest > 0f) {
            float room = Math.max(unit.maxHealth * shieldCapRatio - unit.shield, 0f);
            float added = Math.min(rest, room);
            if (added > 0f) {
                unit.shield += added;
                gaveShield = true;
            }
        }

        if (toHealth > 0f || gaveShield) {
            Fx.heal.at(unit.x, unit.y);
        }
    }
}
