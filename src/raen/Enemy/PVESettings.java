package raen.Enemy;
import arc.Core;
import arc.Events;
import mindustry.Vars;
import mindustry.game.EventType;
import raen.Bullet.RaenApplyBlock;
import raen.Bullet.RaenMatrix;
public class PVESettings {
    public static final String KEY_DIFFICULTY = "raen-pve-difficulty";
    /** 「作用于所有单位」开关，默认关闭。 */
    public static final String KEY_ALL_TEAMS  = "raen-pve-all-teams";
    /** 「核心自带 0 层能量施加领域」开关，默认关闭。 */
    public static final String KEY_CORE_FIELD = "raen-pve-core-field";
    /** 「启动矩阵网」开关，默认关闭。 */
    public static final String KEY_MATRIX = "raen-pve-matrix";
    /** 矩阵网：是否无视敌方核心禁建范围生成节点（默认关闭 = 不生成）。 */
    public static final String KEY_MATRIX_IGNORE_CORE = "raen-pve-matrix-ignore-core";
    /** 矩阵网：是否无视敌人出生点禁建范围生成节点（默认关闭 = 不生成）。 */
    public static final String KEY_MATRIX_IGNORE_SPAWN = "raen-pve-matrix-ignore-spawn";
    public static final int OFF    = 0;
    public static final int EASY   = 1;
    public static final int HARD   = 2;
    public static final int DEFAULT = EASY;

    // ---- 效果等级：低级 / 中级 / 高级 ----
    public static final int TIER_LOW   = 0;
    public static final int TIER_MID   = 1;
    public static final int TIER_HIGH  = 2;
    public static final int TIER_COUNT = 3;

    /** 各难度抽取效果等级的概率，索引 = difficulty - EASY，列依次为 低 / 中 / 高。 */
    private static final float[][] TIER_CHANCE = {
            {0.66f, 0.33f, 0.01f},   // 简单：66% 低级 / 33% 中级 / 1% 高级
            {0.07f, 0.66f, 0.27f},   // 困难：7%  低级 / 66% 中级 / 27% 高级
    };

    /** 困难难度在「单位等级」基础上额外增加的效果数量，索引 = 单位等级 - 1。 */
    private static final int[] HARD_EXTRA = {0, 1, 1, 2, 3};

    private PVESettings() {}
    public static void init() {
        Events.on(EventType.ClientLoadEvent.class, event -> registerSlider());
        // 启动时把存档里的开关值灌给核心领域系统（注册已在 RaenBlocks.loadContent 里完成）
        RaenApplyBlock.CoreFields.setEnabled(isCoreFieldEnabled());
        // 矩阵网同样在启动时恢复开关值；两个「无视禁建」规则一起恢复
        RaenMatrix.setIgnoreCoreNoBuild(isMatrixIgnoreCore());
        RaenMatrix.setIgnoreSpawnNoBuild(isMatrixIgnoreSpawn());
        RaenMatrix.setEnabled(isMatrixEnabled());
    }
    public static int getDifficulty() {
        if (Core.settings == null) return DEFAULT;
        int value = Core.settings.getInt(KEY_DIFFICULTY, DEFAULT);
        // 旧版本的 2(普通) / 3(困难) 一并归入困难
        if (value < OFF)  return OFF;
        if (value > HARD) return HARD;
        return value;
    }
    public static boolean isEnabled() {
        return getDifficulty() != OFF;
    }
    /**
     * 强化是否作用于所有队伍的单位。
     * 默认关闭：只给敌方波次单位挂效果；开启后不再按队伍筛选。
     */
    public static boolean isAllTeams() {
        if (Core.settings == null) return false;
        return Core.settings.getBool(KEY_ALL_TEAMS, false);
    }

    /**
     * 核心是否自带 0 层能量的不可变施加领域（默认关闭）。
     * 领域只挂主标签、不挂物品 / 液体标签；具体逻辑在 {@link RaenApplyBlock.CoreFields}。
     */
    public static boolean isCoreFieldEnabled() {
        if (Core.settings == null) return false;
        return Core.settings.getBool(KEY_CORE_FIELD, false);
    }

    /** 是否启用矩阵节点网（默认关闭）。 */
    public static boolean isMatrixEnabled() {
        if (Core.settings == null) return false;
        return Core.settings.getBool(KEY_MATRIX, false);
    }

    /** 矩阵节点是否允许生成在敌方核心禁建范围内（默认关闭）。 */
    public static boolean isMatrixIgnoreCore() {
        if (Core.settings == null) return false;
        return Core.settings.getBool(KEY_MATRIX_IGNORE_CORE, false);
    }

    /** 矩阵节点是否允许生成在敌人出生点禁建范围内（默认关闭）。 */
    public static boolean isMatrixIgnoreSpawn() {
        if (Core.settings == null) return false;
        return Core.settings.getBool(KEY_MATRIX_IGNORE_SPAWN, false);
    }
    public static float getDifficultyMultiplier() {
        switch (getDifficulty()) {
            case EASY: return 1f;   // 简单
            case HARD: return 2f;   // 困难
            default:   return 1f;   // 关闭（不会被使用）
        }
    }
    /** 效果数量上限：简单不额外增加（= 单位等级），困难按单位等级额外增加。 */
    public static int getEffectCap(int unitTier) {
        int tier = Math.max(1, Math.min(HARD_EXTRA.length, unitTier));
        if (getDifficulty() == HARD) return tier + HARD_EXTRA[tier - 1];
        return tier;
    }
    /** 按当前难度掷一次效果等级，返回 TIER_LOW / TIER_MID / TIER_HIGH。 */
    public static int rollTier() {
        int index = getDifficulty() - EASY;
        if (index < 0 || index >= TIER_CHANCE.length) index = DEFAULT - EASY;
        float[] chance = TIER_CHANCE[index];
        float roll = (float) Math.random();
        if (roll < chance[TIER_LOW]) return TIER_LOW;
        if (roll < chance[TIER_LOW] + chance[TIER_MID]) return TIER_MID;
        return TIER_HIGH;
    }
    public static String label(int value) {
        switch (value) {
            case OFF:  return Core.bundle.get("raen.difficulty.off");
            case EASY: return Core.bundle.get("raen.difficulty.easy");
            case HARD: return Core.bundle.get("raen.difficulty.hard");
            default:   return Core.bundle.get("raen.difficulty.unknown");
        }
    }
    private static void registerSlider() {
        if (Vars.ui == null || Vars.ui.settings == null) return;
        try {
            Vars.ui.settings.addCategory(Core.bundle.get("raen.category"), table -> {
                table.sliderPref(
                        KEY_DIFFICULTY,
                        DEFAULT,
                        OFF,
                        HARD,
                        PVESettings::label
                );
                // 难度滑块下方的开关：开启后强化从「仅敌方」变为「所有队伍」。
                table.checkPref(KEY_ALL_TEAMS, false);
                // 第二个开关：地图内的核心自带 0 层能量正方形施加领域（只挂主标签）。
                // 用带回调的重载：点一下立即生效，不用等下次进图 / 下次扫描。
                table.checkPref(KEY_CORE_FIELD, false, value -> RaenApplyBlock.CoreFields.setEnabled(value));

                // 矩阵网总开关：默认关闭；打开后才显示下面两个「无视禁建」规则。
                // 关闭时把已经挂在单位身上的 MatrixA/B/C 随机替换掉（详见 BuffManager）。
                table.checkPref(KEY_MATRIX, false, value -> {
                    RaenMatrix.setEnabled(value);
                    BuffManager.onMatrixSettingChanged(value);
                });

                // 两个附加规则直接用标准 checkPref：会进入 settings 列表，重建时不会丢；
                // 始终显示，矩阵总开关关闭时只保存值、不生效。
                table.checkPref(KEY_MATRIX_IGNORE_CORE, false,
                        value -> RaenMatrix.setIgnoreCoreNoBuild(value));
                table.checkPref(KEY_MATRIX_IGNORE_SPAWN, false,
                        value -> RaenMatrix.setIgnoreSpawnNoBuild(value));
            });
        } catch (Exception e) {
            arc.util.Log.err("raen-pve: 难度滑块注册失败", e);
        }
    }
}
