package raen.Bullet;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.graphics.g2d.TextureRegion;
import arc.math.Mathf;
import arc.struct.LongMap;
import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Time;
import arc.util.io.Reads;
import arc.util.io.Writes;
import mindustry.Vars;
import mindustry.entities.Units;
import mindustry.game.EventType;
import mindustry.game.SpawnGroup;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Bullet;
import mindustry.gen.Groups;
import mindustry.gen.Healthc;
import mindustry.gen.Unit;
import mindustry.graphics.Drawf;
import mindustry.graphics.Layer;
import mindustry.io.SaveFileReader;
import mindustry.io.SaveVersion;
import mindustry.world.Tile;
import java.io.DataInput;
import java.io.DataOutput;
import raen.Bullet.RaenApplyBlock.RaenApplyBlockBuild;

import static mindustry.Vars.tilesize;

/**
 * 三角网格节点阵。
 *
 * <p>几何：以世界原点 (0,0) 为基准，用边长 {@link #SIDE} 的等边三角形共边铺满地图。
 * 顶点集合即晶格点 P(i,j) = (S*i + S/2*j, S*sqrt(3)/2*j)，每个内部节点恰有 6 条 60° 间隔的边。
 * 所有施加领域方块共用这一套节点坐标，因此各自的拓展在相遇时自然合并为同一张网。</p>
 *
 * <p>充能入口只有一个：{@link RaenApplyBlockBuild} 每帧调用 {@link #charge(RaenApplyBlockBuild, int)}。
 * 每 6 点有效能量（6 种物品，且方块必须通电）折算 1 能量/秒；未通电时
 * {@link RaenApplyBlockBuild#effectiveEnergy()} 会降到 3，因此不会充能。</p>
 *
 * <p>节点规则与原实现一致：节点按队伍分别储能，低于容量 60% 时各阵营共存，超过后按 1:1 互抢抵消；
 * 存了谁的能量，节点就替谁攻击 / 治疗 / 拦截子弹；另外每 tick 可花 1 能量，给范围内一发
 * <b>没有任何标签</b>的己方子弹施加一次「已接通施加领域方块」的效果（随机选一个方块）。</p>
 *
 * <p><b>新增的两条地图规则</b>（由设置开关控制）：
 * <ul>
 *   <li>{@link #ignoreCoreNoBuild}：不再略过敌方核心禁建范围内的节点（默认关）；</li>
 *   <li>{@link #ignoreSpawnNoBuild}：不再略过敌人出生点禁建范围内的节点（默认关）。</li>
 * </ul>
 * 两个都关时，己方节点会跳过这两个范围内的节点（不生成、不充能、不展开）；
 * 只开一个就只放行对应范围；<b>两个都开 = 全图生成 / 充能</b>，等同于测试模组里的原始节点网。</p>
 */
public final class RaenMatrix {

    public static final Color GOLD = Color.valueOf("ffd54a");
    /** 自定义存档块名称：即使地图里没有施加领域方块，矩阵快照也能独立保存。 */
    private static final String SAVE_CHUNK = "raen-matrix";
    /** 等边三角形边长，36 格 */
    public static final float SIDE = 36f * tilesize;
    /** 行高 = 边长 * sin(60°) */
    public static final float ROW = SIDE * 0.8660254037844386f;

    /** 六个延伸方向，按 0°/60°/120°/180°/240°/300° 排列（晶格坐标增量） */
    private static final int[][] DIRS = {
            {1, 0}, {0, 1}, {-1, 1}, {-1, 0}, {0, -1}, {1, -1}
    };

    /** 每 6 点施加领域能量提供 1 能量/秒。 */
    public static final int ENERGY_PER_CHARGE = 6;
    /** 节点给一发干净子弹施加一次领域效果的能量成本。 */
    public static final float TAG_COST = 1f;

    // ---------- 可调参数 ----------
    public float maxEnergy = 120f;
    public float attackRange = SIDE / 1.7320508075688772f;
    /** 攻击伤害：每秒固定 15 + 目标当前生命 1%。按 sec 结算，避免 60fps 下翻倍。 */
    public float damagePerSecond = 15f;
    public float percentPerSecond = 0.01f;
    /** 攻击能量消耗：每秒 5 点。 */
    public float energyPerSecond = 5f;
    public float retargetInterval = 0.25f;
    public float bulletCost = 1f;
    public float bulletLinkTime = 0.15f;
    public float healEnergyPerSec = 3f;
    public float healMaxFrac = 0.006f;
    public float healLostFrac = 0.0045f;
    public float healBasics = 5f;
    public float healRetargetInterval = 0.25f;
    public Color healColor = Color.valueOf("98ffa9");
    public int bulletMaxPerSec = 10;
    public float contestThreshold = 0.6f;
    public float ringRadius = 1.5f * tilesize;
    public float ringAlpha = 1.25f;
    public float hexSide = 2f * tilesize;
    public float hexAlpha = 1.25f;
    public float hexRotSpeed = 3f;
    public float linkAlpha = 0.3f;
    public float attackLinkAlpha = 0.55f;
    public float boltGlobalCooldown = 2.5f;
    public float boltLife = 0.45f;
    public float boltIntervalMin = 5f, boltIntervalMax = 10f;
    public boolean showGrid = false;
    public float drawMinEnergy = 0.5f;
    /** 节点总能量（不限队伍）超过该比例才启动；启动后可一直消耗到绘制下限。 */
    public float activationThreshold = 0.08f;

    public TextureRegion laser, laserStart, laserEnd;
    public float laserWidth = 0.55f;
    private boolean texturesLoaded;

    // ---------- 全图共享状态 ----------
    private static final RaenMatrix config = new RaenMatrix();
    private static final LongMap<Node> nodes = new LongMap<>();
    private static final Seq<Source> sources = new Seq<>();
    /** 「矩阵」状态携带者：按各自速率给最近节点充能。 */
    private static final Seq<UnitSource> unitSources = new Seq<>();
    private static final ObjectMap<Unit, UnitSource> unitSourcesByUnit = new ObjectMap<>();
    private static final Seq<Node> writeTmp = new Seq<>();
    private static final Seq<Team> teamBuf = new Seq<>();
    private static final Seq<Team> zeroBuf = new Seq<>();
    private static final Seq<Lightning> bolts = new Seq<>();
    /** tagPass 每 tick 缓存一次所有启用中的施加领域方块，用来判断子弹是否已被领域覆盖 */
    private static final Seq<RaenApplyBlockBuild> fieldCache = new Seq<>();

    private static boolean hooks;
    private static boolean enabled;
    private static boolean ignoreCoreNoBuild;
    private static boolean ignoreSpawnNoBuild;
    private static int revealRevision;
    private static float boltCooldown;
    private static int boltStamp;

    private static Unit foundUnit;
    private static Building foundBuild;
    private static float foundDist2;
    private static Bullet foundBullet;
    private static float foundBulletDist2;
    private static Unit foundHealUnit;
    private static Building foundHealBuild;
    private static float foundHealFrac;

    private RaenMatrix() {}

    public static void init() {
        if (hooks) return;
        hooks = true;
        // 与原实现一致：走 beforeGameUpdate，确保先于建筑 updateTile 结算战斗
        Events.run(EventType.Trigger.beforeGameUpdate, RaenMatrix::tick);
        // 节点给子弹挂标签要等所有领域方块 updateTile 跑完：重叠区域先由领域挂上，
        // 节点在 afterGameUpdate 只处理仍然干净的子弹，避免白扣 1 能量。
        Events.run(EventType.Trigger.afterGameUpdate, RaenMatrix::tagPass);
        Events.run(EventType.Trigger.draw, RaenMatrix::drawAll);
        // 建筑创建前清空，避免读档时把上一张图的节点带进来
        Events.on(EventType.WorldLoadBeginEvent.class, e -> reset());
        Events.on(EventType.ResetEvent.class, e -> reset());
        // 矩阵状态是全局的，不能只靠施加领域方块写进存档。
        // 用自定义存档块：地图里一个领域方块都没有时也能保存/恢复。
        SaveVersion.addCustomChunk(SAVE_CHUNK, new SaveFileReader.CustomChunk() {
            @Override
            public void write(DataOutput stream) {
                RaenMatrix.write(new Writes(stream));
            }

            @Override
            public void read(DataInput stream) {
                reset();
                RaenMatrix.read(new Reads(stream));
            }

            @Override
            public boolean shouldWrite() {
                return enabled;
            }
        });
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** 设置界面开关：关闭时清空节点 / 充能源，开启时从空网重新开始。 */
    public static void setEnabled(boolean on) {
        if (enabled == on) return;
        enabled = on;
        reset();
    }

    public static void setIgnoreCoreNoBuild(boolean on) {
        ignoreCoreNoBuild = on;
    }

    public static void setIgnoreSpawnNoBuild(boolean on) {
        ignoreSpawnNoBuild = on;
    }

    private static void reset() {
        for (int i = 0; i < sources.size; i++) {
            Source s = sources.get(i);
            if (s != null && s.build != null && s.build.matrixSource == s) {
                s.build.matrixSource = null;
            }
        }
        nodes.clear();
        sources.clear();
        unitSources.clear();
        unitSourcesByUnit.clear();
        bolts.clear();
        zeroBuf.clear();
        boltCooldown = 0f;
        revealRevision++;
        foundUnit = null;
        foundBuild = null;
        foundBullet = null;
        foundHealUnit = null;
        foundHealBuild = null;
    }

    // ======================== 充能入口 ========================

    /**
     * 由施加领域方块每帧调用。只有 {@code effectiveEnergy} 达到 6 才「连接」矩阵网并充能，
     * 因此断电时即使装了 6 种以上物品也不会给矩阵供能，也不计入可施加标签的方块。
     * <p>充能速率 = {@code effectiveEnergy / 6} 每秒，<b>允许非整数</b>（7 能量 = 1.167/秒）；
     * 有效能量掉到 6 以下时主动断开充能源；重新达到 6 后会重新找最近节点连接。
     */
    public static void charge(RaenApplyBlockBuild build, int effectiveEnergy) {
        if (!enabled || build == null || build.team == null || !build.isValid() || !build.enabled) return;
        if (Vars.state == null || !Vars.state.isGame() || Vars.state.isPaused()) return;

        if (effectiveEnergy < ENERGY_PER_CHARGE) {
            // 不足 6 点有效能量 = 不连接；已经连接的要断开（否则节点还能拿它当标签来源）
            removeSource(build);
            return;
        }

        float rate = effectiveEnergy / (float) ENERGY_PER_CHARGE;
        Source src = build.matrixSource;
        if (src == null) {
            src = new Source(build);
            build.matrixSource = src;
            sources.add(src);
        }
        src.charge(rate, Time.delta / 60f);
    }

    /**
     * 「矩阵」状态携带者接入电网：按 {@code rate} 能量/秒给最近的己方节点充能。
     * 同一个单位重复调用只会刷新速率，不会重复接入。
     */
    public static void connectUnit(Unit unit, float rate) {
        if (!enabled || unit == null || unit.team == null || !unit.isValid() || rate <= 0f) return;
        UnitSource src = unitSourcesByUnit.get(unit);
        if (src == null) {
            src = new UnitSource(unit, rate);
            unitSourcesByUnit.put(unit, src);
            unitSources.add(src);
        } else {
            src.rate = rate;
        }
    }

    /** 单位死亡 / 状态被摘掉时断开连接。 */
    public static void disconnectUnit(Unit unit) {
        if (unit == null) return;
        UnitSource src = unitSourcesByUnit.remove(unit);
        if (src != null) unitSources.remove(src, true);
    }

    /** 方块被摧毁 / 拆除时移除充能源。 */
    public static void removeSource(RaenApplyBlockBuild build) {
        if (build == null) return;
        Source src = build.matrixSource;
        if (src != null) {
            sources.remove(src, true);
            build.matrixSource = null;
        }
    }

    // ======================== 晶格几何 ========================

    private static long key(int i, int j) {
        return ((long) i << 32) ^ (j & 0xffffffffL);
    }

    private static float nodeX(int i, int j) {
        return SIDE * i + SIDE * 0.5f * j;
    }

    private static float nodeY(int j) {
        return ROW * j;
    }

    /** 节点是否在地图范围内（含边界） */
    private static boolean inside(float x, float y) {
        if (Vars.world == null) return false;
        float w = Vars.world.width() * tilesize;
        float h = Vars.world.height() * tilesize;
        return x >= -0.01f && y >= -0.01f && x <= w + 0.01f && y <= h + 0.01f;
    }

    private static Node node(int i, int j) {
        return nodes.get(key(i, j));
    }

    /** 点亮节点（只计一次，并让所有方块在下一 tick 刷新队列） */
    private static void reveal(Node n) {
        if (n == null || n.revealed) return;
        n.revealed = true;
        revealRevision++;
    }

    /** 只在图内创建节点（不检查禁建规则；读档 / 已存在的节点走这里） */
    private static Node nodeOrCreate(int i, int j) {
        long k = key(i, j);
        Node n = nodes.get(k);
        if (n != null) return n;
        float x = nodeX(i, j);
        float y = nodeY(j);
        if (!inside(x, y)) return null;
        n = new Node(i, j, x, y);
        nodes.put(k, n);
        return n;
    }

    /**
     * 找到离世界坐标最近的、允许本阵营生成的图内节点。
     * 与旧实现的区别：候选点要先过 {@link #canGenerate(float, float, Team)}，
     * 被核心 / 出生点禁建区挡住就不作为起始节点。
     */
    private static Node nearestNode(float wx, float wy, Team team) {
        int j0 = Math.round(wy / ROW);
        int bestI = 0, bestJ = 0;
        boolean found = false;
        float bestD = Float.MAX_VALUE;
        for (int dj = -2; dj <= 2; dj++) {
            int j = j0 + dj;
            if (j < 0) continue;
            int i0 = Math.round((wx - SIDE * 0.5f * j) / SIDE);
            for (int di = -2; di <= 2; di++) {
                int i = i0 + di;
                float x = nodeX(i, j);
                float y = nodeY(j);
                if (!inside(x, y)) continue;
                if (!canGenerate(x, y, team)) continue;
                float d = Mathf.dst2(wx, wy, x, y);
                if (d < bestD) {
                    bestD = d;
                    bestI = i;
                    bestJ = j;
                    found = true;
                }
            }
        }
        return found ? nodeOrCreate(bestI, bestJ) : null;
    }

    private static Color colorOf(Team team) {
        return team == null ? GOLD : team.color;
    }

    // ======================== 禁建规则 ========================

    /**
     * 己方节点是否「略过」这个位置。
     * <p>
     * 两个 ignore 开关都关时，敌方核心 / 出生点禁建区内的节点会被己方跳过；
     * 打开对应 ignore 就只放行那一个范围；两个都开 = 全图生成 / 充能（测试模组状态）。
     */
    private static boolean blockedByRule(float x, float y, Team team) {
        if (team == null) return true;
        if (!ignoreCoreNoBuild && inEnemyCoreNoBuild(x, y, team)) return true;
        return !ignoreSpawnNoBuild && inEnemySpawnNoBuild(x, y, team);
    }

    /** 节点是否允许在 (x,y) 生成 / 展开。 */
    private static boolean canGenerate(float x, float y, Team team) {
        return !blockedByRule(x, y, team);
    }

    /**
     * 己方是否允许给该节点充能。
     * <p>与 {@link #canGenerate(float, float, Team)} 共用同一套规则：被略过的节点既不生成、
     * 也不充能；两个 ignore 都打开后全图放行，和测试模组里的原始节点网一致。
     */
    private static boolean canCharge(float x, float y, Team team) {
        return !blockedByRule(x, y, team);
    }

    /** 原版地图规则：敌方核心禁建半径（含各队的 extraCoreBuildRadius / protectCores）。 */
    private static boolean inEnemyCoreNoBuild(float x, float y, Team team) {
        if (Vars.state == null || Vars.state.teams == null) return false;
        return Vars.state.teams.anyEnemyCoresWithinBuildRadius(team, x, y);
    }

    /**
     * 原版地图规则：敌人出生点禁建半径（{@code rules.dropZoneRadius}）。
     * <p>
     * 出生点不是「除波次队以外全算敌人」：{@code rules.spawns} 里的每个
     * {@link SpawnGroup} 都有自己的 {@code team}（null = 波次队），这些队伍的单位在
     * 自己的出生点范围内必须能激活节点——哪怕「无视出生点禁建」开关是关闭的。
     * 没有对应 SpawnGroup 的裸 spawn 图块按波次队处理。
     */
    private static boolean inEnemySpawnNoBuild(float x, float y, Team team) {
        if (Vars.state == null || Vars.state.rules == null || Vars.spawner == null || Vars.world == null) return false;
        float r = Vars.state.rules.dropZoneRadius;
        if (r <= 0f) return false;
        float r2 = r * r;

        // 先按 SpawnGroup 的 team 判归属：范围内只要有一个己方 spawn group，就不算敌方出生点。
        boolean anyGroup = false;
        boolean own = false;
        for (int i = 0; i < Vars.state.rules.spawns.size; i++) {
            SpawnGroup sg = Vars.state.rules.spawns.get(i);
            if (sg == null || sg.type == null) continue;
            Tile t = Vars.world.tile(sg.spawn);
            if (t == null || Mathf.dst2(x, y, t.worldx(), t.worldy()) > r2) continue;
            anyGroup = true;
            Team groupTeam = sg.team == null ? Vars.state.rules.waveTeam : sg.team;
            if (groupTeam == team) {
                own = true;
                break;
            }
        }
        if (anyGroup) return !own;

        // 没有 SpawnGroup 信息（例如纯编辑器摆放的 spawn 图块）：默认归波次队。
        if (team == Vars.state.rules.waveTeam) return false;
        Seq<Tile> spawns = Vars.spawner.getSpawns();
        for (int i = 0; i < spawns.size; i++) {
            Tile t = spawns.get(i);
            if (t != null && Mathf.dst2(x, y, t.worldx(), t.worldy()) <= r2) return true;
        }
        return false;
    }

    // ======================== 逻辑 tick ========================

    private static void tick() {
        if (!enabled) return;
        if (Vars.world == null || Vars.state == null || !Vars.state.isGame() || Vars.state.isPaused()) return;
        if (nodes.isEmpty() && sources.isEmpty() && unitSources.isEmpty()) return;

        float sec = Time.delta / 60f;
        if (sec <= 0f) return;

        // 清理失效 / 不再满足连接条件的充能源（建筑被拆、禁用、有效能量掉到 6 以下）
        for (int s = sources.size - 1; s >= 0; s--) {
            Source src = sources.get(s);
            if (src == null || src.build == null || !src.build.isValid() || !src.build.enabled
                    || src.build.effectiveEnergy() < ENERGY_PER_CHARGE) {
                if (src != null && src.build != null && src.build.matrixSource == src) {
                    src.build.matrixSource = null;
                }
                sources.remove(s);
            }
        }

        // 清理失效的「矩阵」状态单位并按各自速率给最近节点充能
        for (int u = unitSources.size - 1; u >= 0; u--) {
            UnitSource src = unitSources.get(u);
            if (src == null || src.unit == null || !src.unit.isValid() || src.unit.dead()) {
                if (src != null && src.unit != null) unitSourcesByUnit.remove(src.unit);
                unitSources.remove(u);
                continue;
            }
            src.charge(sec);
        }

        // 闪电特效：全局冷却 + 存活时间
        boltCooldown = Math.max(0f, boltCooldown - sec);
        for (int i = bolts.size - 1; i >= 0; i--) {
            Lightning l = bolts.get(i);
            l.life -= sec;
            if (l.life <= 0f) bolts.remove(i);
        }

        float actionFloor = config.actionEnergyFloor();
        for (Node n : nodes.values()) {
            if (n.total() < actionFloor) n.active = false;
            if (n.total() < actionFloor && !n.hasFx()) continue;
            n.combat(config, sec);
        }
    }

    /**
     * 节点挂标签的独立阶段：放在 {@code afterGameUpdate}，也就是所有施加领域方块
     * 的 {@code updateTile} 之后。
     * <p>
     * 领域与节点范围重叠时，领域已经在 {@code updateTile} 里给子弹挂上标签；这里再扫时
     * {@link RaenBulletMarks#hasAnyMark} 为 true，节点直接跳过，不会白花 1 能量。
     * 另外缓存了所有同队启用中的领域，{@code tagBullet()} 会再检查目标是否落在
     * {@code rangePx()} 内 —— 覆盖“子弹本 tick 刚进入领域边界、领域还没来及挂”的情况。
     */
    private static void tagPass() {
        if (!enabled) return;
        if (Vars.world == null || Vars.state == null || !Vars.state.isGame() || Vars.state.isPaused()) return;
        if (nodes.isEmpty()) return;

        // 领域 updateTile 已经跑完；把启用中的领域缓存一次，tagBullet 用来判断“这颗子弹
        // 已经/即将被领域覆盖”，避免节点白扣能量（尤其是子弹本 tick 刚进入领域边界的情况）。
        fieldCache.clear();
        for (Building b : Groups.build) {
            if (b instanceof RaenApplyBlockBuild f && f.isValid() && f.enabled) {
                fieldCache.add(f);
            }
        }

        for (Node n : nodes.values()) {
            if (n.teams.isEmpty()) continue;
            teamBuf.clear();
            for (Team team : n.teams.keys()) teamBuf.add(team);
            for (int i = 0; i < teamBuf.size; i++) {
                Team team = teamBuf.get(i);
                TeamStore st = n.teams.get(team);
                if (st != null) n.tagBullet(team, st, config, fieldCache);
            }
            teamBuf.clear();
        }
    }

    /** 一次 tick 行动的最低能量：攻击 5/60、治疗 3/60；取最小值 0.05 作为耗尽线。 */
    public float actionEnergyFloor() {
        return Math.max(0.0001f, Math.min(energyPerSecond, healEnergyPerSec) / 60f);
    }

    private void refreshTextures() {
        if (texturesLoaded || Core.atlas == null) return;
        String base = RaenBlocks.applyField == null ? "raen-applyField" : RaenBlocks.applyField.name;
        laser = Core.atlas.find(base + "-laser",
                Core.atlas.find("parallax-laser", Core.atlas.find("minelaser")));
        laserStart = Core.atlas.find(base + "-laser-start",
                Core.atlas.find("parallax-laser-start", Core.atlas.find("parallax-laser-end", laser)));
        laserEnd = Core.atlas.find(base + "-laser-end",
                Core.atlas.find("parallax-laser-end", laser));
        texturesLoaded = true;
    }

    // ======================== 闪电特效 ========================

    private static void spawnBolt(Source b, RaenMatrix cfg) {
        if (b == null || b.build == null) return;
        Node src = b.source;
        if (src == null || src.total() <= 0f) return;

        Lightning l = new Lightning();
        l.team = b.build == null ? null : b.build.team;
        l.max = l.life = Math.max(0.1f, cfg.boltLife);

        boltStamp++;
        src.stamp = boltStamp;
        addBoltSeg(l, b.build.x, b.build.y, src.x, src.y);
        boltBranch(l, src, null, 3);

        if (l.segs > 0) bolts.add(l);
    }

    private static void boltBranch(Lightning l, Node n, Node from, int depth) {
        if (depth <= 0) return;
        for (int d = 0; d < 6; d++) {
            if (l.segs >= Lightning.MAX_SEGS) return;
            Node m = node(n.i + DIRS[d][0], n.j + DIRS[d][1]);
            if (m == null || m == from) continue;
            if (m.total() <= 0f) continue;
            if (m.stamp == boltStamp) continue;
            m.stamp = boltStamp;
            addBoltSeg(l, n.x, n.y, m.x, m.y);
            boltBranch(l, m, n, depth - 1);
        }
    }

    /** 一段闪电拆成两小段，中点加随机抖动，画出来才有折线感 */
    private static void addBoltSeg(Lightning l, float x1, float y1, float x2, float y2) {
        if (l.segs >= Lightning.MAX_SEGS) return;
        int o = l.segs * 6;
        float dx = x2 - x1, dy = y2 - y1;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.001f) len = 1f;
        float nx = -dy / len, ny = dx / len;
        float off = Mathf.range(7f);
        l.data[o] = x1;
        l.data[o + 1] = y1;
        l.data[o + 2] = (x1 + x2) * 0.5f + nx * off;
        l.data[o + 3] = (y1 + y2) * 0.5f + ny * off;
        l.data[o + 4] = x2;
        l.data[o + 5] = y2;
        l.segs++;
    }

    // ======================== 绘制 ========================

    private static void drawAll() {
        if (!enabled || Vars.world == null || nodes.isEmpty()) return;
        RaenMatrix cfg = config;
        cfg.refreshTextures();

        float rr = cfg.ringRadius;
        float linkA = cfg.linkAlpha;
        float ringA = cfg.ringAlpha;
        float hexA = cfg.hexAlpha;
        float atkA = cfg.attackLinkAlpha;
        float hexRot = Time.time * cfg.hexRotSpeed;
        float laserW = cfg.laserWidth;
        // 非 active 节点仍用 drawMinEnergy；active 节点可低于它，直到一次行动都付不起（0.05）。
        float minDraw = cfg.drawMinEnergy;
        float hitLife = cfg.bulletLinkTime;

        // 最顶层，确保不会被任何建筑/单位/特效遮挡
        Draw.z(Layer.max);
        Lines.stroke(0.8f);

        if (cfg.showGrid) {
            Draw.color(GOLD, linkA * 0.4f);
            for (Node n : nodes.values()) {
                for (int d = 0; d < 6; d++) {
                    Node m = node(n.i + DIRS[d][0], n.j + DIRS[d][1]);
                    if (m != null && (n.i < m.i || (n.i == m.i && n.j < m.j))) {
                        Lines.line(n.x, n.y, m.x, m.y);
                    }
                }
            }
        }

        // 有能量的节点之间连线（细线），颜色取两端中能量占优的队伍
        Lines.stroke(0.9f);
        for (Node n : nodes.values()) {
            if (n.total() < minDraw) continue;
            for (int d = 0; d < 6; d++) {
                Node m = node(n.i + DIRS[d][0], n.j + DIRS[d][1]);
                if (m == null || m.total() < minDraw) continue;
                if (!(n.i < m.i || (n.i == m.i && n.j < m.j))) continue;
                Team dominant = n.total() >= m.total() ? n.dominantTeam() : m.dominantTeam();
                Draw.color(colorOf(dominant), linkA);
                Lines.line(n.x, n.y, m.x, m.y);
            }
        }

        // 方块到自身起始节点的连接线，用方块队伍颜色
        Lines.stroke(0.8f);
        for (Source s : sources) {
            if (s.build == null || s.source == null || s.source.total() < minDraw) continue;
            Draw.color(colorOf(s.build.team), linkA);
            Lines.line(s.build.x, s.build.y, s.source.x, s.source.y);
        }

        // 「矩阵」状态单位到自身节点的连接线，用单位队伍颜色
        Lines.stroke(0.8f);
        for (UnitSource s : unitSources) {
            if (s.unit == null || !s.unit.isValid() || s.unit.dead()
                    || s.source == null || s.source.total() < minDraw) continue;
            Draw.color(colorOf(s.unit.team), linkA);
            Lines.line(s.unit.x, s.unit.y, s.source.x, s.source.y);
        }

        // 节点圆环 + 旋转正六边形装饰（无能量不绘制）
        float hex = cfg.hexSide;
        float maxE = cfg.maxEnergy;
        for (Node n : nodes.values()) {
            float total = n.total();
            boolean bodyVisible = total >= minDraw
                    || (n.active && total >= cfg.actionEnergyFloor());
            if (!bodyVisible && !n.hasFx()) continue;

            if (bodyVisible) {
                float covered = 0f;
                Lines.stroke(1.8f);
                for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                    if (e.value.energy <= 0f) continue;
                    float frac = Mathf.clamp(e.value.energy / maxE, 0f, 1f - covered);
                    if (frac <= 0f) continue;
                    covered += frac;
                    Draw.color(colorOf(e.key), ringA);
                    Lines.arc(n.x, n.y, rr, frac, 90f - covered * 360f, 48);
                }

                Team team = n.dominantTeam();
                Draw.color(colorOf(team), hexA);
                Lines.stroke(0.8f);
                Lines.poly(n.x, n.y, 6, hex, hexRot);
                Fill.circle(n.x, n.y, 2.2f);
            }

            // 持续连接光束：每个阵营一条，强度随锁定状态平滑升降
            if (cfg.laser != null) {
                for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                    TeamStore st = e.value;
                    if (st.beamStrength <= 0.01f) continue;
                    Draw.color(colorOf(e.key), atkA);
                    Drawf.laser(cfg.laser, cfg.laserStart, cfg.laserEnd,
                            n.x, n.y, st.beamX, st.beamY, laserW * st.beamStrength);
                }

                // 治疗光束
                for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                    TeamStore st = e.value;
                    if (st.healStrength <= 0.01f) continue;
                    Draw.color(cfg.healColor, 0.5f * st.healStrength);
                    Drawf.laser(cfg.laser, cfg.laserStart, cfg.laserEnd,
                            n.x, n.y, st.healX, st.healY, laserW * 0.75f * st.healStrength);
                }
            }

            // 拦截子弹的连线
            if (hitLife > 0f) {
                for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                    TeamStore st = e.value;
                    if (st.hitT <= 0f) continue;
                    float a = Mathf.clamp(st.hitT / hitLife, 0f, 1f);
                    Draw.color(colorOf(e.key), a * 0.9f);
                    Lines.stroke(1.2f * a + 0.3f);
                    Lines.line(n.x, n.y, st.hitX, st.hitY);
                    Fill.circle(st.hitX, st.hitY, 1.6f + 2.2f * a);
                }
                Lines.stroke(0.8f);
            }
        }

        // 周期性闪电
        if (bolts.size > 0) {
            Lines.stroke(1.5f);
            for (Lightning l : bolts) {
                Draw.color(colorOf(l.team), Mathf.clamp(l.life / l.max, 0f, 1f));
                for (int i = 0; i < l.segs; i++) {
                    int o = i * 6;
                    Lines.line(l.data[o], l.data[o + 1], l.data[o + 2], l.data[o + 3]);
                    Lines.line(l.data[o + 2], l.data[o + 3], l.data[o + 4], l.data[o + 5]);
                }
            }
        }
        Draw.reset();
    }

    // ======================== 节点数据 ========================

    private static final class TeamStore {
        float energy;
        float bulletTimer;
        float retarget;
        Unit targetUnit;
        Building targetBuild;
        /** 攻击的百分比伤害按「每秒开始时的生命」结算，避免每 tick 读当前生命导致总伤害衰减。 */
        Healthc attackBaseTarget;
        float attackBaseHealth;
        float attackBaseTimer;
        float beamStrength;
        float beamX, beamY;
        float hitX, hitY, hitT;
        Unit healUnit;
        Building healBuild;
        float healRetarget;
        float healStrength;
        float healX, healY;
    }

    private static final class Lightning {
        static final int MAX_SEGS = 48;
        Team team;
        float life, max;
        int segs;
        final float[] data = new float[MAX_SEGS * 6];
    }

    private static final class Node {
        final int i, j;
        final float x, y;
        final ObjectMap<Team, TeamStore> teams = new ObjectMap<>();
        /** 每个阵营各自只展开一次，避免 A 队被禁建挡住后 B 队也永远不展开 */
        final ObjectSet<Team> expandedTeams = new ObjectSet<>();
        /** 有邻居被禁建挡住时的下次重试时间（tick），核心被拆后还能继续向外长 */
        float nextExpandAt;
        boolean revealed;
        boolean active;
        int stamp;

        Node(int i, int j, float x, float y) {
            this.i = i;
            this.j = j;
            this.x = x;
            this.y = y;
        }

        float total() {
            float sum = 0f;
            for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) sum += e.value.energy;
            return sum;
        }

        float energyOf(Team team) {
            TeamStore st = team == null ? null : teams.get(team);
            return st == null ? 0f : st.energy;
        }

        TeamStore store(Team team) {
            TeamStore st = teams.get(team);
            if (st == null) {
                st = new TeamStore();
                teams.put(team, st);
            }
            return st;
        }

        Team dominantTeam() {
            Team best = null;
            float max = 0f;
            for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                if (e.value.energy > max) {
                    max = e.value.energy;
                    best = e.key;
                }
            }
            return best;
        }

        void addEnergy(Team team, float amount, RaenMatrix cfg) {
            if (team == null || amount <= 0f) return;
            store(team).energy += amount;
            resolveContest(cfg);
        }

        /** 读档用：同一节点可能被多个方块各写一遍，取最大值而不是累加 */
        void putEnergy(Team team, float amount) {
            if (team == null) return;
            TeamStore st = store(team);
            if (amount > st.energy) st.energy = amount;
        }

        void spend(Team team, float amount) {
            TeamStore st = teams.get(team);
            if (st == null) return;
            st.energy = Math.max(0f, st.energy - amount);
        }

        void prune() {
            teamBuf.clear();
            for (Team t : teams.keys()) teamBuf.add(t);
            for (int i = 0; i < teamBuf.size; i++) {
                TeamStore st = teams.get(teamBuf.get(i));
                if (st == null || (st.energy <= 0.0001f && st.beamStrength <= 0.01f
                        && st.healStrength <= 0.01f && st.hitT <= 0f)) {
                    teams.remove(teamBuf.get(i));
                }
            }
            teamBuf.clear();
        }

        boolean hasFx() {
            for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                if (e.value.beamStrength > 0.01f || e.value.hitT > 0f
                        || e.value.healStrength > 0.01f) return true;
            }
            return false;
        }

        void resolveContest(RaenMatrix cfg) {
            if (teams.size < 2) return;

            float limit = cfg.contestThreshold > 0f ? cfg.maxEnergy * cfg.contestThreshold : 0f;
            float total = total();
            if (total <= limit + 0.0001f) return;

            for (int guard = 0; guard < 8; guard++) {
                if (total <= limit + 0.0001f || teams.size < 2) break;

                int n = 0;
                float minE = Float.MAX_VALUE;
                for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                    if (e.value.energy > 0.0001f) {
                        n++;
                        minE = Math.min(minE, e.value.energy);
                    }
                }
                if (n < 2) break;

                float share = Math.min((total - limit) / n, minE);
                for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                    e.value.energy = Math.max(0f, e.value.energy - share);
                }

                zeroBuf.clear();
                for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                    if (e.value.energy <= 0.0001f) zeroBuf.add(e.key);
                }
                for (int i = 0; i < zeroBuf.size; i++) teams.remove(zeroBuf.get(i));
                zeroBuf.clear();

                total = total();
            }
        }

        /** 充满后向 6 个方向展开下游；每个阵营各自只展开一次 */
        void expand(Team team) {
            if (team == null || expandedTeams.contains(team)) return;
            if (Time.time < nextExpandAt) return;

            boolean blocked = false;
            for (int d = 0; d < 6; d++) {
                int ni = i + DIRS[d][0], nj = j + DIRS[d][1];
                float nx = nodeX(ni, nj), ny = nodeY(nj);
                if (!inside(nx, ny)) continue;
                Node m = node(ni, nj);
                // 已有节点也要过规则：黄方可能早就在自己的核心禁建区里点亮了节点，
                // 红方不能因为「这个节点已经存在」就直接 reveal / 继续往里长。
                if (!canGenerate(nx, ny, team)) {
                    // 被敌方核心 / 出生点禁建区挡住：不把 expanded 定死，
                    // 5 秒后再试一次，核心被拆后网络还能继续长过去。
                    blocked = true;
                    continue;
                }
                if (m == null) {
                    m = nodeOrCreate(ni, nj);
                }
                reveal(m);
            }

            if (blocked) {
                nextExpandAt = Time.time + 5f * 60f;
            } else {
                expandedTeams.add(team);
            }
        }

        /** 未启动 / 跌破绘制阈值时只让残留光束淡出，不产生新行动。 */
        private void fadeFx(float sec) {
            for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                TeamStore st = e.value;
                st.beamStrength = Mathf.lerpDelta(st.beamStrength, 0f, 0.1f);
                st.healStrength = Mathf.lerpDelta(st.healStrength, 0f, 0.1f);
                if (st.hitT > 0f) st.hitT = Math.max(0f, st.hitT - sec);
            }
        }

        void combat(RaenMatrix cfg, float sec) {
            if (teams.isEmpty()) return;

            // 规则中途变化 / 旧存档可能已经把能量留在禁建区：先把这些队伍的能量清掉。
            // 必须在启动判定之前做，否则「能量不足、未启动」的节点会一直保留非法能量。
            boolean cleared = false;
            for (ObjectMap.Entry<Team, TeamStore> e : teams.entries()) {
                if (!canCharge(x, y, e.key)) {
                    e.value.energy = 0f;
                    e.value.beamStrength = 0f;
                    e.value.healStrength = 0f;
                    e.value.hitT = 0f;
                    cleared = true;
                }
            }
            if (cleared) prune();
            if (teams.isEmpty()) return;

            float total = total();

            // 剩余能量不足以支撑任何一次行动：停用并隐藏，视为耗尽。
            // 必须重新攒到 8% 以上才再次启动。
            if (total < cfg.actionEnergyFloor()) {
                active = false;
                fadeFx(sec);
                prune();
                return;
            }

            // 未启动：总能量（不限队伍）必须严格大于 8% 才启动。
            if (!active) {
                if (total > cfg.maxEnergy * cfg.activationThreshold) {
                    active = true;
                } else {
                    fadeFx(sec);
                    prune();
                    return;
                }
            }

            teamBuf.clear();
            for (Team t : teams.keys()) teamBuf.add(t);

            float r2 = cfg.attackRange * cfg.attackRange;

            for (int k = 0; k < teamBuf.size; k++) {
                Team team = teamBuf.get(k);
                TeamStore st = teams.get(team);
                if (st == null) continue;

                if (st.targetUnit != null && (!st.targetUnit.isValid() || st.targetUnit.team == team
                        || Mathf.dst2(x, y, st.targetUnit.x(), st.targetUnit.y()) > r2)) {
                    st.targetUnit = null;
                    st.retarget = 0f;
                }
                if (st.targetBuild != null && (!st.targetBuild.isValid() || st.targetBuild.team == team
                        || Mathf.dst2(x, y, st.targetBuild.x, st.targetBuild.y) > r2)) {
                    st.targetBuild = null;
                    st.retarget = 0f;
                }

                float attackCost = cfg.energyPerSecond * sec;

                // 百分比伤害按「本秒开始时」的生命快照结算；若期间换目标则重新快照。
                Healthc attackTarget = st.targetUnit != null ? st.targetUnit : st.targetBuild;
                if (attackTarget != st.attackBaseTarget) {
                    st.attackBaseTarget = attackTarget;
                    st.attackBaseTimer = 0f;
                    st.attackBaseHealth = attackTarget == null ? 0f : attackTarget.health();
                }

                st.retarget = Math.max(0f, st.retarget - sec);
                if (st.targetUnit == null && st.targetBuild == null && st.retarget <= 0f
                        && st.energy >= attackCost) {
                    acquire(team, st, cfg);
                    st.retarget = cfg.retargetInterval;
                }

                boolean firing = false;
                if ((st.targetUnit != null || st.targetBuild != null) && st.energy >= attackCost) {
                    spend(team, attackCost);
                    float tickDamage = (cfg.damagePerSecond + st.attackBaseHealth * cfg.percentPerSecond) * sec;
                    if (st.targetUnit != null) {
                        st.targetUnit.damage(tickDamage);
                        st.beamX = st.targetUnit.x();
                        st.beamY = st.targetUnit.y();
                    } else {
                        st.targetBuild.damage(team, tickDamage);
                        st.beamX = st.targetBuild.x;
                        st.beamY = st.targetBuild.y;
                    }
                    st.attackBaseTimer += sec;
                    if (st.attackBaseTimer >= 1f) {
                        st.attackBaseTimer -= 1f;
                        st.attackBaseHealth = st.attackBaseTarget == null ? 0f : st.attackBaseTarget.health();
                    }
                    firing = true;
                }
                if (!firing) {
                    st.attackBaseTarget = null;
                    st.attackBaseTimer = 0f;
                }
                st.beamStrength = Mathf.lerpDelta(st.beamStrength, firing ? 1f : 0f, 0.1f);
                if (st.hitT > 0f) st.hitT = Math.max(0f, st.hitT - sec);

                healTick(team, st, cfg, sec);
                absorbBullets(team, st, cfg, sec);
            }
            teamBuf.clear();

            if (total() < cfg.actionEnergyFloor()) active = false;
            prune();
        }

        void acquire(Team team, TeamStore st, RaenMatrix cfg) {
            foundUnit = null;
            foundBuild = null;
            foundDist2 = cfg.attackRange * cfg.attackRange;

            Units.nearbyEnemies(team, x, y, cfg.attackRange, u -> {
                if (!u.isValid()) return;
                float d = Mathf.dst2(x, y, u.x(), u.y());
                if (d < foundDist2) {
                    foundDist2 = d;
                    foundUnit = u;
                    foundBuild = null;
                }
            });
            if (Vars.indexer != null) {
                Vars.indexer.eachBlock(null, x, y, cfg.attackRange,
                        b -> b.isValid() && b.team != team,
                        b -> {
                            float d = Mathf.dst2(x, y, b.x, b.y);
                            if (d < foundDist2) {
                                foundDist2 = d;
                                foundBuild = b;
                                foundUnit = null;
                            }
                        });
            }

            st.targetUnit = foundUnit;
            st.targetBuild = foundBuild;
            foundUnit = null;
            foundBuild = null;
        }

        void healTick(Team team, TeamStore st, RaenMatrix cfg, float sec) {
            float r2 = cfg.attackRange * cfg.attackRange;

            if (st.healUnit != null) {
                Unit u = st.healUnit;
                if (!u.isValid() || u.team != team || u.health >= u.maxHealth
                        || Mathf.dst2(x, y, u.x(), u.y()) > r2) {
                    st.healUnit = null;
                    st.healRetarget = 0f;
                }
            }
            if (st.healBuild != null) {
                Building b = st.healBuild;
                if (!b.isValid() || b.team != team || b.health >= b.block.health
                        || Mathf.dst2(x, y, b.x, b.y) > r2) {
                    st.healBuild = null;
                    st.healRetarget = 0f;
                }
            }

            float costPerTick = cfg.healEnergyPerSec / 60f;

            st.healRetarget = Math.max(0f, st.healRetarget - sec);
            if (st.healUnit == null && st.healBuild == null && st.healRetarget <= 0f
                    && st.energy >= costPerTick) {
                acquireHeal(team, st, cfg);
                st.healRetarget = cfg.healRetargetInterval;
            }

            boolean healing = false;
            if ((st.healUnit != null || st.healBuild != null) && st.energy >= costPerTick) {
                spend(team, costPerTick);
                if (st.healUnit != null) {
                    Unit u = st.healUnit;
                    float max = u.maxHealth;
                    u.heal((max * cfg.healMaxFrac + (max - u.health) * cfg.healLostFrac + cfg.healBasics) * sec);
                    st.healX = u.x();
                    st.healY = u.y();
                } else {
                    Building b = st.healBuild;
                    float max = b.block.health;
                    b.heal((max * cfg.healMaxFrac + (max - b.health) * cfg.healLostFrac + cfg.healBasics) * sec);
                    st.healX = b.x;
                    st.healY = b.y;
                }
                healing = true;
            }
            st.healStrength = Mathf.lerpDelta(st.healStrength, healing ? 1f : 0f, 0.1f);
        }

        void acquireHeal(Team team, TeamStore st, RaenMatrix cfg) {
            foundHealUnit = null;
            foundHealBuild = null;
            foundHealFrac = 2f;

            Units.nearby(team, x, y, cfg.attackRange, u -> {
                if (!u.isValid() || u.team != team || u.health >= u.maxHealth) return;
                float frac = u.health / u.maxHealth;
                if (frac < foundHealFrac) {
                    foundHealFrac = frac;
                    foundHealUnit = u;
                    foundHealBuild = null;
                }
            });
            if (Vars.indexer != null) {
                Vars.indexer.eachBlock(team, x, y, cfg.attackRange,
                        b -> b.health < b.block.health,
                        b -> {
                            float frac = b.health / b.block.health;
                            if (frac < foundHealFrac) {
                                foundHealFrac = frac;
                                foundHealBuild = b;
                                foundHealUnit = null;
                            }
                        });
            }

            st.healUnit = foundHealUnit;
            st.healBuild = foundHealBuild;
            foundHealUnit = null;
            foundHealBuild = null;
        }

        void absorbBullets(Team team, TeamStore st, RaenMatrix cfg, float sec) {
            float step = 1f / Math.max(1, cfg.bulletMaxPerSec);
            float r = cfg.attackRange;
            st.bulletTimer = Math.min(st.bulletTimer + sec, 1f);
            while (st.bulletTimer >= step) {
                st.bulletTimer -= step;
                if (st.energy < cfg.bulletCost) {
                    st.bulletTimer = 0f;
                    break;
                }
                foundBullet = null;
                foundBulletDist2 = r * r;
                Groups.bullet.intersect(x - r, y - r, r * 2f, r * 2f, b -> {
                    if (b == null || !b.isAdded() || b.team == team || b.team == Team.derelict) return;
                    float d = Mathf.dst2(x, y, b.x, b.y);
                    if (d < foundBulletDist2) {
                        foundBulletDist2 = d;
                        foundBullet = b;
                    }
                });
                Bullet target = foundBullet;
                foundBullet = null;
                if (target == null) {
                    st.bulletTimer = 0f;
                    break;
                }
                spend(team, cfg.bulletCost);
                st.hitX = target.x;
                st.hitY = target.y;
                st.hitT = cfg.bulletLinkTime;
                target.absorbed = true;
                target.remove();
            }
        }

        /**
         * 节点用 1 能量给范围内<b>没有任何标签</b>的己方子弹施加一次「接通方块的领域效果」。
         * <p>
         * 每 tick 最多处理 1 发（能量本身是限速）；多个施加方块接入时按蓄水池抽样随机选一个。
         * 只有方块真的挂上标签才扣 1 能量，避免空领域白扣。
         */
        void tagBullet(Team team, TeamStore st, RaenMatrix cfg, Seq<RaenApplyBlockBuild> fields) {
            if (!active || st.energy < TAG_COST || sources.isEmpty()) return;

            float r = cfg.attackRange;
            foundBullet = null;
            foundBulletDist2 = r * r;
            Groups.bullet.intersect(x - r, y - r, r * 2f, r * 2f, b -> {
                if (b == null || !b.isAdded() || b.team != team || b.type == null) return;
                // 已有任何标签 / 外来 data、碎片、临时盾、持续型子弹都跳过
                if (RaenBulletMarks.hasAnyMark(b)) return;
                if (RaenShards.isFragSpawned(b.type)) return;
                if (b.type == RaenShieldBullet.type) return;
                if (RaenApplyBlock.isContinuousType(b.type)) return;
                float d = Mathf.dst2(x, y, b.x, b.y);
                if (d < foundBulletDist2) {
                    foundBulletDist2 = d;
                    foundBullet = b;
                }
            });

            Bullet target = foundBullet;
            foundBullet = null;
            if (target == null) return;

            // 如果这颗子弹已经在某个同队施加领域的范围内，交给领域处理：
            // updateTile 已经给它挂过标签（或本 tick 刚进入、下一 tick 会挂），节点不再花 1 能量。
            for (int i = 0; i < fields.size; i++) {
                RaenApplyBlockBuild f = fields.get(i);
                if (f.team != team) continue;
                float range = f.rangePx();
                if (range > 0f && target.dst2(f.x, f.y) <= range * range) return;
            }

            // 蓄水池抽样：从所有「队伍相同、且本节点在其充能队列里」的方块中均匀抽一个
            Source pick = null;
            int count = 0;
            for (int i = 0; i < sources.size; i++) {
                Source s = sources.get(i);
                if (s == null || s.build == null || !s.build.isValid() || !s.build.enabled) continue;
                // 只有「有效能量 ≥ 6」的方块才算已连接；不足 6 / 断电的方块不能作为标签来源
                if (s.build.effectiveEnergy() < ENERGY_PER_CHARGE) continue;
                if (s.build.team != team || s.build.matrixSource != s
                        || s.source == null || s.queue.size == 0) continue;
                if (!s.queue.contains(this, true)) continue;
                count++;
                if (Mathf.random(count - 1) == 0) pick = s;
            }
            if (pick == null) return;

            if (pick.build.applyMatrixEffect(target)) {
                spend(team, TAG_COST);
                if (total() < config.actionEnergyFloor()) active = false;
            }
        }
    }

    /** 每个施加领域方块自己的充能源：起始节点 + 按距离排序的队列 + 闪电计时。 */
    public static final class Source {
        public final RaenApplyBlockBuild build;
        Node source;
        final Seq<Node> queue = new Seq<>();
        int seenRevision = -1;
        float boltTimer;
        /** 没找到起始节点时的重试间隔（秒），避免每帧做 25 个候选点的禁建查询 */
        float sourceRetry;

        Source(RaenApplyBlockBuild build) {
            this.build = build;
            boltTimer = Mathf.random(config.boltIntervalMin, config.boltIntervalMax);
        }

        void charge(float rate, float sec) {
            if (sec <= 0f || build == null || !build.isValid() || build.team == null) return;

            if (source == null) {
                sourceRetry -= sec;
                if (sourceRetry > 0f) return;
                sourceRetry = 1f;
                source = nearestNode(build.x, build.y, build.team);
                if (source == null) return;
            }
            if (!canCharge(source.x, source.y, build.team)) {
                source = null;
                queue.clear();
                seenRevision = -1;
                return;
            }
            reveal(source);

            // 周期性闪电：方块 → 起始节点 → 6 向散开
            boltTimer -= sec;
            if (boltTimer <= 0f) {
                boltTimer = Mathf.random(config.boltIntervalMin, config.boltIntervalMax);
                if (boltCooldown <= 0f) {
                    spawnBolt(this, config);
                    boltCooldown = config.boltGlobalCooldown;
                }
            }

            if (seenRevision != revealRevision) rebuildQueue();
            if (queue.isEmpty()) return;

            Team team = build.team;
            Node target = null;
            for (int k = 0; k < queue.size; k++) {
                Node n = queue.get(k);
                if (n.energyOf(team) >= config.maxEnergy - 0.0001f) {
                    if (canCharge(n.x, n.y, team)) n.expand(team);
                    continue;
                }
                // 对应「无视」开关关闭时，禁建区内的节点被己方略过（不充能、不展开）
                if (!canCharge(n.x, n.y, team)) continue;
                target = n;
                break;
            }
            if (target == null) return;

            float mine = target.energyOf(team);
            float add = Math.min(config.maxEnergy - mine, rate * sec);
            if (add <= 0f) return;
            target.addEnergy(team, add, config);
        }

        void rebuildQueue() {
            if (source == null || build == null) return;
            reveal(source);
            queue.clear();
            for (Node n : nodes.values()) {
                if (n.revealed) queue.add(n);
            }
            queue.sort((a, b) -> Float.compare(
                    Mathf.dst2(a.x, a.y, build.x, build.y), Mathf.dst2(b.x, b.y, build.x, build.y)));
            seenRevision = revealRevision;
        }
    }

    /** 「矩阵」状态单位的供能源：连接最近的己方节点，按固定速率充能。 */
    public static final class UnitSource {
        public final Unit unit;
        public float rate;
        /** 单位只固定连接这一个最近节点；满能量后沿网络队列把能量送到下游，连线不改。 */
        Node source;
        /** 当前矩阵网里所有已点亮节点，按到 source 的距离排序；满节点跳过后继续找下一个。 */
        final Seq<Node> queue = new Seq<>();
        int seenRevision = -1;
        /** 没找到起始节点时的重试间隔（秒）。 */
        float sourceRetry;

        UnitSource(Unit unit, float rate) {
            this.unit = unit;
            this.rate = rate;
        }

        void charge(float sec) {
            if (sec <= 0f || unit == null || unit.team == null || !unit.isValid() || unit.dead()) return;

            sourceRetry -= sec;
            if (source == null) {
                if (sourceRetry > 0f) return;
                sourceRetry = 1f;
                source = nearestNode(unit.x, unit.y, unit.team);
                queue.clear();
                seenRevision = -1;
                if (source == null) return;
            } else if (sourceRetry <= 0f) {
                // 每秒复核一次：单位走远、节点被新出现的核心 / 出生点禁建区覆盖时换节点。
                sourceRetry = 1f;
                Team team = unit.team;
                float maxDist = SIDE * 0.6f;
                if (!canCharge(source.x, source.y, team)
                        || Mathf.dst2(unit.x, unit.y, source.x, source.y) > maxDist * maxDist) {
                    source = nearestNode(unit.x, unit.y, team);
                    queue.clear();
                    seenRevision = -1;
                    if (source == null) return;
                }
            }

            Team team = unit.team;
            if (!canCharge(source.x, source.y, team)) {
                source = null;
                queue.clear();
                seenRevision = -1;
                return;
            }
            reveal(source);
            float mine = source.energyOf(team);

            // 最近节点还有容量：单位只给它充能，连线也固定指向它。
            if (mine < config.maxEnergy - 0.0001f) {
                addEnergy(source, team, sec);
                return;
            }

            // 最近节点满了：先向四周展开，然后沿网络队列把能量送到最近的非满节点。
            // 队列包含整张已点亮网络（不限制在 source 附近），所以时间足够时可以像建筑源一样铺满全图。
            if (canCharge(source.x, source.y, team)) source.expand(team);
            if (seenRevision != revealRevision) rebuildQueue();
            if (queue.isEmpty()) return;

            for (int i = 0; i < queue.size; i++) {
                Node target = queue.get(i);
                if (target.energyOf(team) >= config.maxEnergy - 0.0001f) {
                    // 队列里每个满节点都要继续向四周展开，否则只有一个起始节点会长出第一圈。
                    if (canCharge(target.x, target.y, team)) target.expand(team);
                    continue;
                }
                if (!canCharge(target.x, target.y, team)) continue;
                reveal(target);
                addEnergy(target, team, sec);
                // 刚充满的节点下一 tick 会进入上面的 expand 分支；这里提前展开可以少等一帧。
                if (target.energyOf(team) >= config.maxEnergy - 0.0001f
                        && canCharge(target.x, target.y, team)) {
                    target.expand(team);
                }
                return;
            }
        }

        private void addEnergy(Node target, Team team, float sec) {
            float mine = target.energyOf(team);
            float add = Math.min(config.maxEnergy - mine, rate * sec);
            if (add <= 0f) return;
            target.addEnergy(team, add, config);
        }

        private void rebuildQueue() {
            if (source == null) return;
            reveal(source);
            queue.clear();
            for (Node n : nodes.values()) {
                if (n.revealed) queue.add(n);
            }
            queue.sort((a, b) -> Float.compare(
                    Mathf.dst2(a.x, a.y, source.x, source.y),
                    Mathf.dst2(b.x, b.y, source.x, source.y)));
            seenRevision = revealRevision;
        }
    }

    // ======================== 存档 ========================

    /** 与旧 {@code NodeMatrixBuild.write} 相同的格式；每个施加领域方块各写一遍已点亮节点。 */
    public static void write(Writes write) {
        if (!enabled) {
            write.i(0);
            return;
        }
        writeTmp.clear();
        for (Node n : nodes.values()) {
            if (n.revealed) writeTmp.add(n);
        }
        write.i(writeTmp.size);
        for (int k = 0; k < writeTmp.size; k++) {
            Node n = writeTmp.get(k);
            write.i(n.i);
            write.i(n.j);
            write.bool(n.revealed);
            int cnt = 0;
            for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                if (e.value.energy > 0.0001f) cnt++;
            }
            write.s((short) cnt);
            for (ObjectMap.Entry<Team, TeamStore> e : n.teams.entries()) {
                if (e.value.energy <= 0.0001f) continue;
                write.s((short) e.key.id);
                write.f(e.value.energy);
            }
        }
        writeTmp.clear();
    }

    public static void read(Reads read) {
        int size = read.i();
        if (size < 0) size = 0;
        boolean apply = enabled;
        for (int k = 0; k < size; k++) {
            int i = read.i();
            int j = read.i();
            boolean rev = read.bool();
            int count = read.s();
            Node n = apply ? nodeOrCreate(i, j) : null;
            for (int t = 0; t < count; t++) {
                Team team = Team.get(read.s());
                float e = read.f();
                if (n != null && team != null) n.putEnergy(team, e);
            }
            if (apply && rev) reveal(n);
        }
        if (apply) {
            for (Node n : nodes.values()) n.resolveContest(config);
        }
    }
}
