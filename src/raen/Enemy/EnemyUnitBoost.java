package raen.Enemy;

import arc.Events;
import arc.util.Time;
import mindustry.Vars;
import mindustry.game.EventType;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustry.type.StatusEffect;

/**
 * 噩梦 / 地狱的敌方单位基础倍率。
 *
 * <p>用一个必定携带、不可抽取的 {@link StatusEffect} 承载伤害 / 攻速 / 血量倍率；
 * 只作用于波次队（敌方），不受「作用于所有单位」开关影响。倍率变化时直接改效果字段，
 * 已携带的单位下一帧自动生效；退回普通难度时摘掉效果。
 */
public final class EnemyUnitBoost {

    private static final float SCAN_INTERVAL = 60f;
    private static final float EFFECT_TIME = 1_000_000_000f;

    private static int lastDifficulty = Integer.MIN_VALUE;
    private static float scanTimer;

    private EnemyUnitBoost() {}

    public static void init() {
        Events.on(EventType.WorldLoadEvent.class, e -> {
            lastDifficulty = PVESettings.getDifficulty();
            syncMultiplier();
            applyAll();
        });
        Events.on(EventType.UnitCreateEvent.class, e -> apply(e.unit));
        Events.on(EventType.UnitSpawnEvent.class, e -> apply(e.unit));
        Events.run(EventType.Trigger.update, EnemyUnitBoost::update);
    }

    private static void update() {
        if (Vars.state == null || !Vars.state.isPlaying()) return;
        if (Vars.net != null && Vars.net.active() && !Vars.net.server()) return;

        int difficulty = PVESettings.getDifficulty();
        if (difficulty != lastDifficulty) {
            lastDifficulty = difficulty;
            syncMultiplier();
            applyAll();
        }

        scanTimer += Time.delta;
        if (scanTimer >= SCAN_INTERVAL) {
            scanTimer = 0f;
            applyAll();
        }
    }

    /** 倍率直接写在共享的效果对象上；已携带者不需要重新施加。 */
    private static void syncMultiplier() {
        StatusEffect effect = raenStatusEffects.EnemyBaseBoost;
        if (effect == null) return;
        float multiplier = PVESettings.getEnemyBaseMultiplier();
        effect.damageMultiplier = multiplier;
        effect.reloadMultiplier = multiplier;
        effect.healthMultiplier = multiplier;
    }

    private static void applyAll() {
        StatusEffect effect = raenStatusEffects.EnemyBaseBoost;
        if (effect == null) return;
        boolean enabled = PVESettings.getEnemyBaseMultiplier() > 1f;

        Groups.unit.each(unit -> {
            if (unit == null || !unit.isValid() || unit.dead()) return;
            if (!isEnemy(unit)) {
                if (hasEffect(unit, effect)) RaenStatusDriver.unapply(unit, effect);
                return;
            }
            if (!enabled) {
                if (hasEffect(unit, effect)) RaenStatusDriver.unapply(unit, effect);
                return;
            }
            ensure(unit, effect);
        });
    }

    private static void apply(Unit unit) {
        if (unit == null || !unit.isValid() || unit.dead()) return;
        if (PVESettings.getEnemyBaseMultiplier() <= 1f) return;
        StatusEffect effect = raenStatusEffects.EnemyBaseBoost;
        if (effect == null || !isEnemy(unit)) return;
        ensure(unit, effect);
    }

    private static void ensure(Unit unit, StatusEffect effect) {
        if (!hasEffect(unit, effect)) {
            RaenStatusDriver.apply(unit, effect, EFFECT_TIME);
        }
    }

    private static boolean hasEffect(Unit unit, StatusEffect effect) {
        return RaenStatusDriver.getDuration(unit, effect) > 0f;
    }

    /** 敌方 = 非玩家队、非中立队，排除玩家控制的单位；不受 allTeams 开关影响。 */
    private static boolean isEnemy(Unit unit) {
        if (Vars.state == null || Vars.state.rules == null || unit == null) return false;
        Team playerTeam = Vars.player != null ? Vars.player.team() : Vars.state.rules.defaultTeam;
        if (playerTeam == null || unit.team == null) return false;
        if (unit.team == playerTeam || unit.team == Team.derelict) return false;
        return !(unit.controller() instanceof Player);
    }
}
