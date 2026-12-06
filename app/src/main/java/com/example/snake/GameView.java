package com.example.snake;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.Random;

/**
 * Snake in the style of the classic Nokia game, drawn with a Material look.
 * Everything is drawn on a Canvas, so it works on Android 4.4 (API 19) without any library.
 */
public class GameView extends View {

    // ===================== Tuning constants =====================
    private static final int COLS = 18;              // board width in cells
    private static final int LEVELS_PER_OBSTACLE_STAGE = 3; // new obstacles every 3 levels
    private static final int BONUS_EVERY = 7;        // a bonus fruit after every 7 fruits
    private static final int BONUS_TICKS = 45;       // how long the bonus fruit stays (in ticks)
    private static final int START_LIVES = 3;
    private static final int START_LEN = 3;
    private static final int MIN_DELAY_MS = 65;      // top speed
    private static final long THEME_FADE_MS = 900;
    private static final long TOAST_MS = 2400;

    // Start speed options: name, starting delay (ms), points multiplier
    private static final String[] SPEED_NAMES = {"איטי מאוד", "איטי", "רגיל", "מהיר"};
    private static final int[] SPEED_BASE = {260, 220, 190, 150};
    private static final float[] SPEED_MULT = {0.5f, 0.75f, 1f, 1.5f};
    private static final String[] SPEED_MULT_TXT = {"0.5", "0.75", "1", "1.5"};

    private static final int ST_MENU = 0, ST_SCORES = 1, ST_READY = 2, ST_PLAYING = 3,
            ST_PAUSED = 4, ST_OVER = 5;

    private static final int[] DX = {0, 1, 0, -1};   // up, right, down, left
    private static final int[] DY = {-1, 0, 1, 0};

    // Themes (one per level, cycling): bg, board, wall, snake head, snake tail, top bar
    private static final int[][] THEMES = {
            {0xFF0F1D24, 0xFF1B3039, 0xFF78909C, 0xFFC6FF00, 0xFF76FF03, 0xFF004D40},
            {0xFF0D1B2A, 0xFF1A2B44, 0xFF90A4AE, 0xFFFFEA00, 0xFFFFAB00, 0xFF0D47A1},
            {0xFF1A1226, 0xFF2A1F3D, 0xFFB39DDB, 0xFF18FFFF, 0xFF00E5FF, 0xFF4A148C},
            {0xFF211510, 0xFF3A2519, 0xFFBCAAA4, 0xFF76FF03, 0xFF00E676, 0xFFBF360C},
            {0xFF1F1013, 0xFF33191E, 0xFFCFA3AA, 0xFF64FFDA, 0xFF1DE9B6, 0xFF880E4F}
    };

    // ===================== Fields =====================
    private final Handler handler = new Handler();
    private final Random rnd = new Random();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final float dens;
    private final SharedPreferences prefs;

    private boolean layoutReady;
    private int cols, rows, cell;
    private float boardLeft, boardTop, topBar;
    private boolean[][] walls;

    private final ArrayList<int[]> snake = new ArrayList<int[]>();
    private final LinkedList<Integer> queue = new LinkedList<Integer>();
    private int curDir;

    private int state = ST_MENU;
    private int menuSel = 0;
    private int speedIdx = 2;   // menu choice
    private int gameSpeed = 2;  // speed of the current game

    private int score, level, lives, levelEaten, sinceBonus, bonusCount, fruitsTotal;
    private boolean newHigh;
    private int lastRank = -1;
    private int fx = -1, fy = -1;
    private int bx = -1, by = -1, bonusType, bonusValue, bonusTicks;

    private final int[] scores = new int[5];

    private boolean saveValid;
    private int saveLevel, saveScore;

    private String readyTitle = "", readySub = "", pausedTitle = "מושהה", pausedSub = null;

    // theme fade
    private final int[] themeFrom = new int[6], themeTo = new int[6], themeCur = new int[6];
    private long themeT0 = 0;
    private boolean themeAnimating;

    // small non-blocking message
    private String toastText;
    private long toastT0;

    private static class Popup {
        int gx, gy;
        String text;
        long t0;
    }

    private final ArrayList<Popup> popups = new ArrayList<Popup>();

    private float touchX, touchY;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (state != ST_PLAYING) return;
            step();
            invalidate();
            if (state == ST_PLAYING) handler.postDelayed(this, delay());
        }
    };

    public GameView(Context context) {
        super(context);
        dens = context.getResources().getDisplayMetrics().density;
        prefs = context.getSharedPreferences("snake", Context.MODE_PRIVATE);
        speedIdx = Math.max(0, Math.min(3, prefs.getInt("speed", 2)));
        loadScores();
        setThemeInstant();
        setFocusable(true);
        setFocusableInTouchMode(true);
        setKeepScreenOn(true);
    }

    private float dp(float v) {
        return v * dens;
    }

    // ===================== Layout =====================
    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w == 0 || h == 0) return;
        topBar = dp(56);
        float margin = dp(12);
        cols = COLS;
        cell = (int) ((w - 2 * margin) / cols);
        float availH = h - topBar - 2 * margin;
        rows = (int) (availH / cell);
        boardLeft = (w - cols * cell) / 2f;
        boardTop = topBar + margin + (availH - rows * cell) / 2f;
        layoutReady = true;
        handler.removeCallbacks(tickRunnable);
        walls = null;
        state = ST_MENU;
        refreshSaveInfo();
        invalidate();
    }

    // ===================== Scores & save =====================
    private void loadScores() {
        String s = prefs.getString("scores", "");
        String[] parts = s.split(",");
        for (int i = 0; i < 5; i++) {
            scores[i] = 0;
            if (i < parts.length) {
                try {
                    scores[i] = Integer.parseInt(parts[i].trim());
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Adds the score to the top 5. Returns the rank (1..5) or -1 if it didn't make it. */
    private int recordScore(int s) {
        if (s <= 0) return -1;
        ArrayList<Integer> l = new ArrayList<Integer>();
        for (int v : scores) if (v > 0) l.add(v);
        l.add(s);
        Collections.sort(l, Collections.reverseOrder());
        int rank = l.indexOf(s) + 1;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            scores[i] = i < l.size() ? l.get(i) : 0;
            if (i > 0) sb.append(',');
            sb.append(scores[i]);
        }
        prefs.edit().putString("scores", sb.toString()).apply();
        return rank <= 5 ? rank : -1;
    }

    private boolean inProgress() {
        return score > 0 || fruitsTotal > 0 || lives < START_LIVES || level > 1;
    }

    private boolean inGameState() {
        return state == ST_READY || state == ST_PLAYING || state == ST_PAUSED;
    }

    /** Saves the current game so it can be continued from the menu. */
    public void saveGame() {
        if (!layoutReady || walls == null || !inGameState() || !inProgress()) return;
        StringBuilder sn = new StringBuilder();
        for (int[] s : snake) sn.append(s[0]).append(',').append(s[1]).append(';');
        StringBuilder wl = new StringBuilder();
        for (int x = 0; x < cols; x++)
            for (int y = 0; y < rows; y++)
                if (walls[x][y]) wl.append(x).append(',').append(y).append(';');
        prefs.edit()
                .putBoolean("has_save", true)
                .putInt("s_cols", cols).putInt("s_rows", rows)
                .putInt("s_score", score).putInt("s_level", level).putInt("s_lives", lives)
                .putInt("s_eaten", levelEaten).putInt("s_since", sinceBonus)
                .putInt("s_bcount", bonusCount).putInt("s_total", fruitsTotal)
                .putInt("s_speed", gameSpeed).putInt("s_dir", curDir)
                .putInt("s_fx", fx).putInt("s_fy", fy)
                .putInt("s_bx", bx).putInt("s_by", by).putInt("s_btype", bonusType)
                .putInt("s_bval", bonusValue).putInt("s_bticks", bonusTicks)
                .putString("s_snake", sn.toString()).putString("s_walls", wl.toString())
                .apply();
    }

    private void clearSave() {
        prefs.edit().putBoolean("has_save", false).apply();
    }

    private void refreshSaveInfo() {
        saveValid = prefs.getBoolean("has_save", false)
                && prefs.getInt("s_cols", 0) == cols && prefs.getInt("s_rows", 0) == rows;
        saveLevel = prefs.getInt("s_level", 1);
        saveScore = prefs.getInt("s_score", 0);
    }

    private boolean loadGame() {
        refreshSaveInfo();
        if (!saveValid) return false;
        try {
            ArrayList<int[]> sn = new ArrayList<int[]>();
            String[] parts = prefs.getString("s_snake", "").split(";");
            for (String part : parts) {
                if (part.length() == 0) continue;
                String[] xy = part.split(",");
                int x = Integer.parseInt(xy[0]), y = Integer.parseInt(xy[1]);
                if (x < 0 || y < 0 || x >= cols || y >= rows) return false;
                sn.add(new int[]{x, y});
            }
            if (sn.size() < 2) return false;
            boolean[][] w = new boolean[cols][rows];
            String[] wp = prefs.getString("s_walls", "").split(";");
            for (String part : wp) {
                if (part.length() == 0) continue;
                String[] xy = part.split(",");
                int x = Integer.parseInt(xy[0]), y = Integer.parseInt(xy[1]);
                if (x < 0 || y < 0 || x >= cols || y >= rows) return false;
                w[x][y] = true;
            }
            snake.clear();
            snake.addAll(sn);
            walls = w;
            score = prefs.getInt("s_score", 0);
            level = Math.max(1, prefs.getInt("s_level", 1));
            lives = Math.max(1, prefs.getInt("s_lives", START_LIVES));
            levelEaten = prefs.getInt("s_eaten", 0);
            sinceBonus = prefs.getInt("s_since", 0);
            bonusCount = prefs.getInt("s_bcount", 0);
            fruitsTotal = prefs.getInt("s_total", 0);
            gameSpeed = Math.max(0, Math.min(3, prefs.getInt("s_speed", 2)));
            curDir = Math.max(0, Math.min(3, prefs.getInt("s_dir", 0)));
            fx = prefs.getInt("s_fx", -1);
            fy = prefs.getInt("s_fy", -1);
            bx = prefs.getInt("s_bx", -1);
            by = prefs.getInt("s_by", -1);
            bonusType = prefs.getInt("s_btype", 0);
            bonusValue = prefs.getInt("s_bval", 0);
            bonusTicks = prefs.getInt("s_bticks", 0);
            if (fx < 0) spawnFruit();
        } catch (Exception e) {
            return false;
        }
        queue.clear();
        popups.clear();
        toastText = null;
        newHigh = false;
        setThemeInstant();
        pausedTitle = "ברוכים השבים";
        pausedSub = "שלב " + level + " · ניקוד " + score;
        state = ST_PAUSED;
        return true;
    }

    // ===================== Theme =====================
    private int themeIndex() {
        return (level - 1) % THEMES.length;
    }

    private void setThemeInstant() {
        int[] t = THEMES[themeIndex()];
        System.arraycopy(t, 0, themeFrom, 0, 6);
        System.arraycopy(t, 0, themeTo, 0, 6);
        System.arraycopy(t, 0, themeCur, 0, 6);
        themeT0 = 0;
        themeAnimating = false;
    }

    private void startThemeTransition() {
        updateTheme();
        System.arraycopy(themeCur, 0, themeFrom, 0, 6);
        System.arraycopy(THEMES[themeIndex()], 0, themeTo, 0, 6);
        themeT0 = SystemClock.uptimeMillis();
    }

    private int[] updateTheme() {
        float f = 1f;
        if (themeT0 != 0) f = Math.min(1f, (SystemClock.uptimeMillis() - themeT0) / (float) THEME_FADE_MS);
        for (int i = 0; i < 6; i++) themeCur[i] = lerp(themeFrom[i], themeTo[i], f);
        themeAnimating = f < 1f;
        return themeCur;
    }

    // ===================== Game logic =====================
    private int stage() {
        return (level - 1) / LEVELS_PER_OBSTACLE_STAGE + 1;
    }

    private int goal() {
        return Math.min(20, 8 + level * 2);
    }

    private int pts(int base) {
        return Math.max(1, Math.round(base * SPEED_MULT[gameSpeed]));
    }

    private int fruitValue() {
        return pts(10 + (level - 1) * 5);
    }

    /**
     * Delay between steps. It only ever shrinks as the game goes on: every fruit
     * and every level makes the snake a bit faster, so level-ups never slow things down.
     */
    private int delay() {
        int d = SPEED_BASE[gameSpeed] - (int) (fruitsTotal * 1.5f) - (level - 1) * 5;
        return Math.max(MIN_DELAY_MS, d);
    }

    private void newGame() {
        handler.removeCallbacks(tickRunnable);
        gameSpeed = speedIdx;
        score = 0;
        level = 1;
        lives = START_LIVES;
        sinceBonus = 0;
        bonusCount = 0;
        fruitsTotal = 0;
        levelEaten = 0;
        newHigh = false;
        popups.clear();
        toastText = null;
        setThemeInstant();
        walls = buildWalls(stage());
        resetSnake();
        spawnFruit();
        state = ST_READY;
        readyTitle = "מוכנים?";
        readySub = "נווטו עם החצים. כל 7 פירות מופיע פרי בונוס שהערך שלו עולה!";
        invalidate();
    }

    private void resetSnake() {
        snake.clear();
        int sx = cols / 2, sy = rows - 4;
        for (int i = 0; i < START_LEN; i++) snake.add(new int[]{sx, sy + i});
        curDir = 0;
        queue.clear();
        bx = by = -1;
        fx = fy = -1;
    }

    private boolean[][] buildWalls(int stage) {
        boolean[][] w = new boolean[cols][rows];
        if (stage >= 2) addLayout(w, (stage - 2) % 4);
        if (stage >= 6) addLayout(w, (stage - 3) % 4);
        for (int x = cols / 2 - 2; x <= cols / 2 + 2; x++)
            for (int y = rows - 8; y < rows; y++)
                if (x >= 0 && x < cols && y >= 0 && y < rows) w[x][y] = false;
        return w;
    }

    private void put(boolean[][] w, int x, int y) {
        if (x >= 0 && x < cols && y >= 0 && y < rows) w[x][y] = true;
    }

    private void addLayout(boolean[][] w, int k) {
        int mid = cols / 2;
        switch (k) {
            case 0: // two vertical bars
                for (int y = rows / 4; y <= rows * 3 / 4; y++) {
                    put(w, cols / 4, y);
                    put(w, cols - 1 - cols / 4, y);
                }
                break;
            case 1: // two horizontal bars with a gap in the middle
                for (int x = 2; x < cols - 2; x++) {
                    if (x >= mid - 1 && x <= mid) continue;
                    put(w, x, rows / 3);
                    put(w, x, rows * 2 / 3);
                }
                break;
            case 2: // corner brackets
                for (int i = 0; i < 5; i++) {
                    put(w, 2 + i, 2);
                    put(w, 2, 2 + i);
                    put(w, cols - 3 - i, 2);
                    put(w, cols - 3, 2 + i);
                    put(w, 2 + i, rows - 3);
                    put(w, 2, rows - 3 - i);
                    put(w, cols - 3 - i, rows - 3);
                    put(w, cols - 3, rows - 3 - i);
                }
                break;
            default: // four 2x2 blocks
                int[] xs = {cols / 4, cols - 1 - cols / 4 - 1};
                int[] ys = {rows / 4, rows * 3 / 4 - 1};
                for (int a : xs)
                    for (int b : ys)
                        for (int i = 0; i < 2; i++)
                            for (int j = 0; j < 2; j++) put(w, a + i, b + j);
        }
    }

    /** Swaps in the next obstacle layout while the game keeps running (never on or near the snake). */
    private void applyNewWalls() {
        boolean[][] nw = buildWalls(stage());
        int[] h = snake.get(0);
        for (int x = 0; x < cols; x++)
            for (int y = 0; y < rows; y++) {
                if (!nw[x][y]) continue;
                boolean bad = Math.abs(x - h[0]) + Math.abs(y - h[1]) <= 6 || (x == bx && y == by);
                if (!bad)
                    for (int[] s : snake)
                        if (s[0] == x && s[1] == y) {
                            bad = true;
                            break;
                        }
                if (bad) nw[x][y] = false;
            }
        walls = nw;
    }

    private boolean isFree(int x, int y) {
        if (x < 0 || y < 0 || x >= cols || y >= rows || walls[x][y]) return false;
        for (int[] s : snake) if (s[0] == x && s[1] == y) return false;
        if (x == fx && y == fy) return false;
        if (x == bx && y == by) return false;
        return true;
    }

    private int[] randomFree() {
        for (int i = 0; i < 300; i++) {
            int x = rnd.nextInt(cols), y = rnd.nextInt(rows);
            if (isFree(x, y)) return new int[]{x, y};
        }
        for (int x = 0; x < cols; x++)
            for (int y = 0; y < rows; y++) if (isFree(x, y)) return new int[]{x, y};
        return null;
    }

    private void spawnFruit() {
        fx = fy = -1;
        int[] c = randomFree();
        if (c != null) {
            fx = c[0];
            fy = c[1];
        }
    }

    private void spawnBonus() {
        int[] c = randomFree();
        if (c == null) return;
        bx = c[0];
        by = c[1];
        bonusType = bonusCount % 6;
        bonusValue = pts(50 + 50 * bonusCount);   // 50, 100, 150, ... keeps growing
        bonusCount++;
        bonusTicks = BONUS_TICKS;
    }

    private void step() {
        if (!queue.isEmpty()) curDir = queue.poll();
        int[] head = snake.get(0);
        int nx = head[0] + DX[curDir], ny = head[1] + DY[curDir];
        boolean eatFruit = (nx == fx && ny == fy);
        boolean eatBonus = (bx >= 0 && nx == bx && ny == by);

        boolean dead = nx < 0 || ny < 0 || nx >= cols || ny >= rows || walls[nx][ny];
        if (!dead) {
            int limit = snake.size() - (eatFruit ? 0 : 1);
            for (int i = 0; i < limit; i++) {
                int[] s = snake.get(i);
                if (s[0] == nx && s[1] == ny) {
                    dead = true;
                    break;
                }
            }
        }
        if (dead) {
            die();
            return;
        }

        snake.add(0, new int[]{nx, ny});
        if (!eatFruit) snake.remove(snake.size() - 1);

        if (bx >= 0) {
            if (eatBonus) {
                score += bonusValue;
                addPopup(nx, ny, "+" + bonusValue);
                bx = by = -1;
            } else if (--bonusTicks <= 0) {
                bx = by = -1;
            }
        }

        if (eatFruit) {
            int v = fruitValue();
            score += v;
            addPopup(nx, ny, "+" + v);
            levelEaten++;
            fruitsTotal++;
            sinceBonus++;
            if (sinceBonus >= BONUS_EVERY) {
                sinceBonus = 0;
                spawnBonus();
            }
            if (levelEaten >= goal()) levelUp();   // the game keeps running
            spawnFruit();
        }
    }

    private void levelUp() {
        int oldStage = stage();
        level++;
        levelEaten = 0;
        int bonus = pts(100 * (level - 1));
        score += bonus;
        startThemeTransition();
        boolean newWalls = stage() != oldStage;
        if (newWalls) applyNewWalls();
        toastText = "שלב " + level + (newWalls ? " - מכשולים חדשים!" : " - המהירות עולה!");
        toastT0 = SystemClock.uptimeMillis();
    }

    private void die() {
        handler.removeCallbacks(tickRunnable);
        queue.clear();
        lives--;
        if (lives <= 0) {
            lastRank = recordScore(score);
            newHigh = lastRank == 1;
            clearSave();
            state = ST_OVER;
        } else {
            walls = buildWalls(stage());
            resetSnake();
            spawnFruit();
            state = ST_READY;
            readyTitle = "אופס!";
            readySub = lives == 1 ? "נשאר לכם חיים אחד אחרון" : "נשארו לכם " + lives + " חיים";
        }
        invalidate();
    }

    // ===================== State and input =====================
    public boolean isPlaying() {
        return state == ST_PLAYING;
    }

    private void startPlaying() {
        handler.removeCallbacks(tickRunnable);
        state = ST_PLAYING;
        handler.postDelayed(tickRunnable, delay());
        invalidate();
    }

    public void pause() {
        if (state == ST_PLAYING) {
            handler.removeCallbacks(tickRunnable);
            state = ST_PAUSED;
            pausedTitle = "מושהה";
            pausedSub = null;
            invalidate();
        }
    }

    /** Back button. Returns true if the game consumed it (false = leave the app). */
    public boolean handleBack() {
        switch (state) {
            case ST_PLAYING:
                pause();
                return true;
            case ST_PAUSED:
            case ST_READY:
                saveGame();
                refreshSaveInfo();
                state = ST_MENU;
                invalidate();
                return true;
            case ST_OVER:
            case ST_SCORES:
                refreshSaveInfo();
                state = ST_MENU;
                invalidate();
                return true;
        }
        return false;
    }

    private void action() {
        switch (state) {
            case ST_MENU:
                menuActivate();
                break;
            case ST_SCORES:
                state = ST_MENU;
                invalidate();
                break;
            case ST_READY:
            case ST_PAUSED:
                startPlaying();
                break;
            case ST_PLAYING:
                pause();
                break;
            case ST_OVER:
                refreshSaveInfo();
                state = ST_MENU;
                invalidate();
                break;
        }
    }

    private void queueDir(int d) {
        int last = queue.isEmpty() ? curDir : queue.getLast();
        if (d == last || d == (last + 2) % 4) return;
        if (queue.size() < 2) queue.add(d);
    }

    private void direction(int d) {
        if (state == ST_MENU) {
            menuDirection(d);
            return;
        }
        if (state == ST_SCORES) {
            state = ST_MENU;
            invalidate();
            return;
        }
        if (state == ST_OVER) return;
        if (state != ST_PLAYING) startPlaying();
        queueDir(d);
    }

    // ---- menu ----
    private void setSpeed(int idx) {
        speedIdx = Math.max(0, Math.min(3, idx));
        prefs.edit().putInt("speed", speedIdx).apply();
        invalidate();
    }

    private void menuDirection(int d) {
        if (d == 0) menuSel = (menuSel + 3) % 4;
        else if (d == 2) menuSel = (menuSel + 1) % 4;
        else if (menuSel == 1) setSpeed(speedIdx + (d == 3 ? 1 : -1)); // left = faster, right = slower
        invalidate();
    }

    private void menuActivate() {
        switch (menuSel) {
            case 0:
                newGame();
                break;
            case 1:
                setSpeed(speedIdx == 3 ? 0 : speedIdx + 1);
                break;
            case 2:
                state = ST_SCORES;
                invalidate();
                break;
            case 3:
                if (loadGame()) invalidate();
                break;
        }
    }

    public boolean handleKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_W:
                direction(0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_D:
                direction(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_S:
                direction(2);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_A:
                direction(3);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_P:
            case KeyEvent.KEYCODE_MENU:
                action();
                return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                touchX = e.getX();
                touchY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
                float dx = e.getX() - touchX, dy = e.getY() - touchY;
                boolean swipe = Math.max(Math.abs(dx), Math.abs(dy)) > dp(24);
                if (state == ST_MENU) {
                    if (!swipe) {
                        int row = menuRowAt(e.getY());
                        if (row >= 0) {
                            menuSel = row;
                            menuActivate();
                            invalidate();
                        }
                    }
                } else if (swipe && state != ST_SCORES) {
                    if (Math.abs(dx) > Math.abs(dy)) direction(dx > 0 ? 1 : 3);
                    else direction(dy > 0 ? 2 : 0);
                } else {
                    action();
                }
                return true;
        }
        return true;
    }

    // ===================== Menu geometry =====================
    private float menuHeader() {
        return Math.min(dp(170), getHeight() * 0.28f);
    }

    private float menuGap() {
        return dp(10);
    }

    private float menuRowH() {
        float rem = getHeight() - menuHeader() - dp(40);
        return Math.min(dp(64), (rem - 3 * menuGap()) / 4f);
    }

    private float menuRowTop(int i) {
        return menuHeader() + i * (menuRowH() + menuGap());
    }

    private int menuRowAt(float y) {
        for (int i = 0; i < 4; i++) {
            float top = menuRowTop(i);
            if (y >= top && y <= top + menuRowH()) return i;
        }
        return -1;
    }

    // ===================== Drawing =====================
    @Override
    protected void onDraw(Canvas c) {
        if (!layoutReady) return;
        if (state == ST_MENU) {
            drawMenu(c);
            return;
        }
        if (state == ST_SCORES) {
            drawScores(c);
            return;
        }
        if (walls == null) return;
        int[] t = updateTheme();
        c.drawColor(t[0]);
        drawBoard(c, t);
        drawTopBar(c, t);
        drawToast(c);
        switch (state) {
            case ST_READY:
                drawDialog(c, t, readyTitle, readySub, "OK או חץ - להתחלה");
                break;
            case ST_PAUSED:
                drawDialog(c, t, pausedTitle, pausedSub, "OK - להמשך  |  חזרה - לתפריט");
                break;
            case ST_OVER:
                String sub = "ניקוד: " + score;
                if (newHigh) sub += "\nשיא חדש!";
                else if (lastRank > 0) sub += "\nמקום " + lastRank + " בטבלת השיאים";
                else sub += "\nהשיא: " + scores[0];
                drawDialog(c, t, "המשחק נגמר", sub, "OK - לתפריט");
                break;
        }
        if (!popups.isEmpty() || toastText != null || themeAnimating) postInvalidateOnAnimation();
    }

    private void text(Canvas c, String s, float x, float y, float size, int color, boolean bold) {
        textA(c, s, x, y, size, color, bold, Paint.Align.CENTER);
    }

    private void textA(Canvas c, String s, float x, float y, float size, int color, boolean bold,
                       Paint.Align align) {
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(align);
        p.setTextSize(size);
        p.setColor(color);
        p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        c.drawText(s, x, y, p);
    }

    // ---- menu screen ----
    private void drawMenu(Canvas c) {
        float w = getWidth(), h = getHeight();
        int[] t = THEMES[0];
        c.drawColor(t[0]);
        float header = menuHeader();

        // decorative snake chasing an apple
        int n = 9;
        float stepX = dp(22), sx = w / 2f - (n - 1) * stepX / 2f + dp(10);
        float dy = header * 0.30f;
        p.setStyle(Paint.Style.FILL);
        for (int i = n - 1; i >= 0; i--) {
            float x = sx + i * stepX;
            float y = dy + (float) Math.sin(i * 0.9) * dp(8);
            p.setColor(lerp(t[3], t[4], i / (n - 1f)));
            c.drawCircle(x, y, dp(9.5f), p);
            if (i == 0) {
                p.setColor(0xFFFFFFFF);
                c.drawCircle(x - dp(3), y - dp(3.5f), dp(3), p);
                c.drawCircle(x - dp(3), y + dp(3.5f), dp(3), p);
                p.setColor(0xFF263238);
                c.drawCircle(x - dp(4), y - dp(3.5f), dp(1.4f), p);
                c.drawCircle(x - dp(4), y + dp(3.5f), dp(1.4f), p);
            }
        }
        drawFruit(c, -1, sx - stepX * 1.2f, dy, dp(9));
        text(c, "סנייק", w / 2f, header * 0.80f, dp(40), 0xFFFFFFFF, true);

        String[] main = {"משחק חדש", "מהירות התחלה", "5 הציונים הגבוהים", "המשך משחק"};
        String[] sub = {
                null,
                SPEED_NAMES[speedIdx] + "  ·  ניקוד x" + SPEED_MULT_TXT[speedIdx],
                null,
                saveValid ? "שלב " + saveLevel + "  ·  ניקוד " + saveScore : "אין משחק שמור"
        };
        float rowH = menuRowH(), left = dp(24), right = w - dp(24);
        for (int i = 0; i < 4; i++) {
            float top = menuRowTop(i);
            boolean sel = (i == menuSel);
            boolean disabled = (i == 3 && !saveValid);
            p.setStyle(Paint.Style.FILL);
            p.setColor(sel ? t[3] : 0x22FFFFFF);
            r.set(left, top, right, top + rowH);
            c.drawRoundRect(r, dp(14), dp(14), p);
            int mainColor = sel ? 0xFF102027 : 0xFFFFFFFF;
            int subColor = sel ? 0xCC102027 : 0xB3FFFFFF;
            if (disabled) {
                mainColor = sel ? 0x99102027 : 0x66FFFFFF;
                subColor = sel ? 0x88102027 : 0x55FFFFFF;
            }
            if (sub[i] != null) {
                text(c, main[i], w / 2f, top + rowH * 0.44f, dp(19), mainColor, true);
                text(c, sub[i], w / 2f, top + rowH * 0.78f, dp(12.5f), subColor, false);
            } else {
                text(c, main[i], w / 2f, top + rowH * 0.62f, dp(19), mainColor, true);
            }
            if (i == 1) {
                drawChevron(c, left + dp(20), top + rowH / 2f, -1, mainColor);
                drawChevron(c, right - dp(20), top + rowH / 2f, 1, mainColor);
            }
        }
        text(c, "חצים לבחירה  ·  OK לאישור", w / 2f, h - dp(16), dp(12), 0x88FFFFFF, false);
    }

    private void drawChevron(Canvas c, float x, float y, int dir, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(2.5f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(color);
        path.reset();
        path.moveTo(x - dir * dp(4), y - dp(7));
        path.lineTo(x + dir * dp(4), y);
        path.lineTo(x - dir * dp(4), y + dp(7));
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
    }

    // ---- high scores screen ----
    private void drawScores(Canvas c) {
        float w = getWidth(), h = getHeight();
        int[] t = THEMES[0];
        c.drawColor(t[0]);
        text(c, "5 הציונים הגבוהים", w / 2f, dp(80), dp(26), 0xFFFFFFFF, true);
        float rowH = Math.min(dp(54), (h - dp(200)) / 5f), gap = dp(10);
        float left = dp(24), right = w - dp(24), top0 = dp(116);
        for (int i = 0; i < 5; i++) {
            float top = top0 + i * (rowH + gap);
            p.setStyle(Paint.Style.FILL);
            p.setColor(i == 0 && scores[0] > 0 ? 0x33FFC107 : 0x22FFFFFF);
            r.set(left, top, right, top + rowH);
            c.drawRoundRect(r, dp(14), dp(14), p);
            // rank badge (right side)
            float bx0 = right - dp(26), by0 = top + rowH / 2f;
            p.setColor(i == 0 ? 0xFFFFC107 : 0x33FFFFFF);
            c.drawCircle(bx0, by0, dp(15), p);
            text(c, String.valueOf(i + 1), bx0, by0 + dp(6), dp(16), i == 0 ? 0xFF212121 : 0xFFFFFFFF, true);
            // score (left side)
            String s = scores[i] > 0 ? String.valueOf(scores[i]) : "-";
            textA(c, s, left + dp(22), by0 + dp(8), dp(22), 0xFFFFFFFF, true, Paint.Align.LEFT);
        }
        text(c, "OK או חזרה - לתפריט", w / 2f, h - dp(20), dp(13), 0x99FFFFFF, false);
    }

    // ---- in-game ----
    private void drawTopBar(Canvas c, int[] t) {
        float w = getWidth();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x33000000);
        c.drawRect(0, topBar, w, topBar + dp(3), p);
        p.setColor(t[5]);
        c.drawRect(0, 0, w, topBar, p);

        String[] labels = {"ניקוד", "שיא", "שלב"};
        int[] vals = {score, Math.max(scores[0], score), level};
        float cw = w / 3f;
        for (int i = 0; i < 3; i++) {
            float cx = w - (i + 0.5f) * cw;
            text(c, labels[i], cx, dp(15), dp(10), 0xB3FFFFFF, false);
            text(c, String.valueOf(vals[i]), cx, dp(35), dp(17), 0xFFFFFFFF, true);
        }

        float heartsW = START_LIVES * dp(17);
        float left = dp(14) + heartsW + dp(8), right = w - dp(14), cy = topBar - dp(9);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x33FFFFFF);
        r.set(left, cy - dp(2), right, cy + dp(2));
        c.drawRoundRect(r, dp(2), dp(2), p);
        float frac = Math.min(1f, (float) levelEaten / goal());
        if (frac > 0) {
            p.setColor(t[3]);
            r.set(right - (right - left) * frac, cy - dp(2), right, cy + dp(2));
            c.drawRoundRect(r, dp(2), dp(2), p);
        }
        for (int i = 0; i < START_LIVES; i++) {
            drawHeart(c, dp(14) + dp(8) + i * dp(17), cy, dp(5), i < lives ? 0xFFFF5252 : 0x44FFFFFF);
        }
    }

    private void drawHeart(Canvas c, float cx, float cy, float s, int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawCircle(cx - s * 0.5f, cy - s * 0.3f, s * 0.55f, p);
        c.drawCircle(cx + s * 0.5f, cy - s * 0.3f, s * 0.55f, p);
        path.reset();
        path.moveTo(cx - s * 1.0f, cy - s * 0.1f);
        path.lineTo(cx, cy + s * 1.0f);
        path.lineTo(cx + s * 1.0f, cy - s * 0.1f);
        path.close();
        c.drawPath(path, p);
    }

    /** Small message at the top of the board. It never pauses or blocks the game. */
    private void drawToast(Canvas c) {
        if (toastText == null) return;
        long age = SystemClock.uptimeMillis() - toastT0;
        if (age > TOAST_MS) {
            toastText = null;
            return;
        }
        float a = age < 250 ? age / 250f : (age > TOAST_MS - 500 ? (TOAST_MS - age) / 500f : 1f);
        p.setTextSize(dp(13));
        p.setTypeface(Typeface.DEFAULT_BOLD);
        float tw = p.measureText(toastText);
        float pw = tw + dp(28), ph = dp(28);
        float x0 = (getWidth() - pw) / 2f, y0 = boardTop + dp(8);
        p.setStyle(Paint.Style.FILL);
        p.setColor(((int) (0xB0 * a) << 24));
        r.set(x0, y0, x0 + pw, y0 + ph);
        c.drawRoundRect(r, ph / 2f, ph / 2f, p);
        text(c, toastText, getWidth() / 2f, y0 + dp(18.5f), dp(13), (((int) (255 * a)) << 24) | 0xFFFFFF, true);
    }

    private void drawBoard(Canvas c, int[] t) {
        float bw = cols * cell, bh = rows * cell, pad = dp(4);
        p.setStyle(Paint.Style.FILL);
        // shadow + card
        p.setColor(0x55000000);
        r.set(boardLeft - pad, boardTop - pad + dp(3), boardLeft + bw + pad, boardTop + bh + pad + dp(3));
        c.drawRoundRect(r, dp(8), dp(8), p);
        p.setColor(t[1]);
        r.set(boardLeft - pad, boardTop - pad, boardLeft + bw + pad, boardTop + bh + pad);
        c.drawRoundRect(r, dp(8), dp(8), p);

        // checkerboard
        p.setColor(0x10FFFFFF);
        for (int x = 0; x < cols; x++)
            for (int y = 0; y < rows; y++)
                if (((x + y) & 1) == 0) {
                    float l = boardLeft + x * cell, tp0 = boardTop + y * cell;
                    c.drawRect(l, tp0, l + cell, tp0 + cell, p);
                }

        // walls
        p.setColor(t[2]);
        for (int x = 0; x < cols; x++)
            for (int y = 0; y < rows; y++)
                if (walls[x][y]) {
                    float l = boardLeft + x * cell, tp0 = boardTop + y * cell;
                    r.set(l + dp(1), tp0 + dp(1), l + cell - dp(1), tp0 + cell - dp(1));
                    c.drawRoundRect(r, dp(4), dp(4), p);
                }

        // regular fruit
        if (fx >= 0) drawFruit(c, -1, cx(fx), cy(fy), cell * 0.38f);

        // bonus fruit + countdown ring
        if (bx >= 0) {
            float x = cx(bx), y = cy(by);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x33FFD54F);
            c.drawCircle(x, y, cell * 0.7f, p);
            drawFruit(c, bonusType, x, y, cell * 0.44f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(2.5f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFFFFD54F);
            r.set(x - cell * 0.66f, y - cell * 0.66f, x + cell * 0.66f, y + cell * 0.66f);
            c.drawArc(r, -90, 360f * bonusTicks / BONUS_TICKS, false, p);
            p.setStyle(Paint.Style.FILL);
        }

        drawSnake(c, t);
        drawPopups(c);
    }

    private float cx(int gx) {
        return boardLeft + gx * cell + cell / 2f;
    }

    private float cy(int gy) {
        return boardTop + gy * cell + cell / 2f;
    }

    private int lerp(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * f) << 16)
                | ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
    }

    private void drawSnake(Canvas c, int[] t) {
        int n = snake.size();
        p.setStyle(Paint.Style.FILL);
        for (int i = n - 1; i >= 0; i--) {
            int[] s = snake.get(i);
            float f = n > 1 ? (float) i / (n - 1) : 0f;
            float l = boardLeft + s[0] * cell, tp0 = boardTop + s[1] * cell;
            float in = i == 0 ? dp(0.3f) : dp(1f);
            // soft dark outline so the snake pops out of the board
            p.setColor(0x88000000);
            r.set(l + in - dp(0.8f), tp0 + in - dp(0.8f) + dp(1f), l + cell - in + dp(0.8f), tp0 + cell - in + dp(0.8f) + dp(1f));
            c.drawRoundRect(r, cell * 0.38f, cell * 0.38f, p);
            // bright body
            p.setColor(lerp(t[3], t[4], f));
            r.set(l + in, tp0 + in, l + cell - in, tp0 + cell - in);
            c.drawRoundRect(r, cell * 0.36f, cell * 0.36f, p);
        }
        // eyes
        int[] h = snake.get(0);
        float hx = cx(h[0]), hy = cy(h[1]);
        float fx0 = DX[curDir], fy0 = DY[curDir];
        float px = -fy0, py = fx0;
        for (int side = -1; side <= 1; side += 2) {
            float ex = hx + fx0 * cell * 0.16f + px * side * cell * 0.2f;
            float ey = hy + fy0 * cell * 0.16f + py * side * cell * 0.2f;
            p.setColor(0xFFFFFFFF);
            c.drawCircle(ex, ey, cell * 0.15f, p);
            p.setColor(0xFF1B1B1B);
            c.drawCircle(ex + fx0 * cell * 0.05f, ey + fy0 * cell * 0.05f, cell * 0.075f, p);
        }
    }

    private void drawPopups(Canvas c) {
        long now = SystemClock.uptimeMillis();
        Iterator<Popup> it = popups.iterator();
        while (it.hasNext()) {
            Popup pp = it.next();
            long age = now - pp.t0;
            if (age > 900) {
                it.remove();
                continue;
            }
            float f = age / 900f;
            float x = Math.max(boardLeft + dp(20), Math.min(boardLeft + cols * cell - dp(20), cx(pp.gx)));
            int alpha = (int) (255 * (1 - f));
            text(c, pp.text, x, cy(pp.gy) - dp(8) - dp(30) * f, dp(17), (alpha << 24) | 0xFFD54F, true);
        }
    }

    private void addPopup(int gx, int gy, String s) {
        Popup pp = new Popup();
        pp.gx = gx;
        pp.gy = gy;
        pp.text = s;
        pp.t0 = SystemClock.uptimeMillis();
        popups.add(pp);
    }

    /** type -1 = regular apple; 0..5 = bonus fruits in increasing value. */
    private void drawFruit(Canvas c, int type, float x, float y, float rad) {
        p.setStyle(Paint.Style.FILL);
        switch (type) {
            case -1: // apple
                p.setColor(0xFFFF5252);
                c.drawCircle(x, y + rad * 0.1f, rad, p);
                p.setColor(0x66FFFFFF);
                c.drawCircle(x - rad * 0.35f, y - rad * 0.2f, rad * 0.25f, p);
                leaf(c, x + rad * 0.1f, y - rad * 0.85f, rad * 0.6f, 0xFF66BB6A);
                break;
            case 0: // cherries
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.5f));
                p.setColor(0xFF66BB6A);
                c.drawLine(x - rad * 0.45f, y + rad * 0.3f, x + rad * 0.15f, y - rad, p);
                c.drawLine(x + rad * 0.5f, y + rad * 0.4f, x + rad * 0.15f, y - rad, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFD50000);
                c.drawCircle(x - rad * 0.45f, y + rad * 0.4f, rad * 0.55f, p);
                c.drawCircle(x + rad * 0.5f, y + rad * 0.5f, rad * 0.55f, p);
                break;
            case 1: // strawberry
                p.setColor(0xFFE53935);
                r.set(x - rad * 0.85f, y - rad * 0.6f, x + rad * 0.85f, y + rad * 0.95f);
                c.drawOval(r, p);
                p.setColor(0xFFFFEE58);
                c.drawCircle(x - rad * 0.3f, y, rad * 0.1f, p);
                c.drawCircle(x + rad * 0.3f, y + rad * 0.1f, rad * 0.1f, p);
                c.drawCircle(x, y + rad * 0.5f, rad * 0.1f, p);
                p.setColor(0xFF43A047);
                r.set(x - rad * 0.6f, y - rad * 0.85f, x + rad * 0.6f, y - rad * 0.3f);
                c.drawOval(r, p);
                break;
            case 2: // orange
                p.setColor(0xFFFF9800);
                c.drawCircle(x, y + rad * 0.1f, rad, p);
                p.setColor(0x55FFFFFF);
                c.drawCircle(x - rad * 0.35f, y - rad * 0.2f, rad * 0.25f, p);
                leaf(c, x + rad * 0.1f, y - rad * 0.85f, rad * 0.6f, 0xFF2E7D32);
                break;
            case 3: // grapes
                float[][] g = {{-0.5f, -0.3f}, {0f, -0.3f}, {0.5f, -0.3f}, {-0.25f, 0.15f}, {0.25f, 0.15f}, {0f, 0.6f}};
                p.setColor(0xFF8E24AA);
                for (float[] o : g) c.drawCircle(x + o[0] * rad, y + o[1] * rad, rad * 0.34f, p);
                leaf(c, x, y - rad * 0.7f, rad * 0.6f, 0xFF43A047);
                break;
            case 4: // lemon
                p.setColor(0xFFFFEB3B);
                r.set(x - rad, y - rad * 0.7f, x + rad, y + rad * 0.7f);
                c.drawOval(r, p);
                p.setColor(0x66FFFFFF);
                c.drawCircle(x - rad * 0.35f, y - rad * 0.2f, rad * 0.2f, p);
                break;
            default: // golden star
                path.reset();
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + i * Math.PI / 5;
                    float rr = (i % 2 == 0) ? rad * 1.1f : rad * 0.5f;
                    float px = x + (float) Math.cos(a) * rr, py = y + (float) Math.sin(a) * rr;
                    if (i == 0) path.moveTo(px, py);
                    else path.lineTo(px, py);
                }
                path.close();
                p.setColor(0xFFFFC107);
                c.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.2f));
                p.setColor(0xFFFF8F00);
                c.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
        }
    }

    private void leaf(Canvas c, float x, float y, float size, int color) {
        p.setColor(color);
        r.set(x - size * 0.2f, y - size * 0.35f, x + size * 0.7f, y + size * 0.15f);
        c.drawOval(r, p);
    }

    private void drawDialog(Canvas c, int[] t, String title, String sub, String hint) {
        float w = getWidth(), h = getHeight();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x99000000);
        c.drawRect(0, 0, w, h, p);

        float cw = Math.min(w - dp(48), dp(320));
        float inner = cw - dp(48);
        StaticLayout sl = null;
        float subH = 0;
        if (sub != null && sub.length() > 0) {
            tp.setTextSize(dp(15));
            tp.setColor(0xFF616161);
            tp.setTypeface(Typeface.DEFAULT);
            sl = new StaticLayout(sub, tp, (int) inner, Layout.Alignment.ALIGN_CENTER, 1.2f, 0f, false);
            subH = sl.getHeight() + dp(10);
        }
        float ch = dp(24) + dp(36) + subH + dp(18) + dp(42) + dp(24);
        float x0 = (w - cw) / 2f, y0 = (h - ch) / 2f;

        p.setColor(0x55000000);
        r.set(x0, y0 + dp(4), x0 + cw, y0 + ch + dp(4));
        c.drawRoundRect(r, dp(14), dp(14), p);
        p.setColor(0xFFFAFAFA);
        r.set(x0, y0, x0 + cw, y0 + ch);
        c.drawRoundRect(r, dp(14), dp(14), p);

        text(c, title, w / 2f, y0 + dp(24) + dp(26), dp(26), 0xFF212121, true);
        float y = y0 + dp(24) + dp(36);
        if (sl != null) {
            c.save();
            c.translate(x0 + dp(24), y + dp(10));
            sl.draw(c);
            c.restore();
            y += subH;
        }
        y += dp(18);
        p.setStyle(Paint.Style.FILL);
        p.setColor(t[5]);
        r.set(x0 + dp(24), y, x0 + cw - dp(24), y + dp(42));
        c.drawRoundRect(r, dp(21), dp(21), p);
        text(c, hint, w / 2f, y + dp(26), dp(13.5f), 0xFFFFFFFF, true);
    }
}
