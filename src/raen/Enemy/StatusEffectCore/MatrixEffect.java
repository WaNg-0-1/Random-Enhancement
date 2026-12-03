package raen.Enemy.StatusEffectCore;

import mindustry.Vars;
import mindustry.entities.units.StatusEntry;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;
import raen.Bullet.RaenMatrix;

/**
 * 矩阵：携带者接入最近的三角矩阵节点，按固定速率给该节点充能。
 * <p>连接与充能都由 {@link RaenMatrix} 统一管理，状态本身只负责登记 / 注销单位。
 */
public class MatrixEffect extends StatusEffect {

    /** 每秒向矩阵节点提供的能量（0.75 / 1.3 / 1.85）。 */
    public float energyPerSecond = 0.75f;

    public MatrixEffect(String name, float energyPerSecond) {
        super(name);
        this.damage = 0f;
        this.transitionDamage = 0f;
        this.energyPerSecond = energyPerSecond;
    }

    @Override
    public void update(Unit unit, StatusEntry entry) {
        super.update(unit, entry);
        if (Vars.net.client()) return;
        if (unit == null || unit.dead() || !unit.isValid()) {
            RaenMatrix.disconnectUnit(unit);
            return;
        }
        RaenMatrix.connectUnit(unit, energyPerSecond);
    }

    @Override
    public void onRemoved(Unit unit) {
        super.onRemoved(unit);
        RaenMatrix.disconnectUnit(unit);
    }
}
