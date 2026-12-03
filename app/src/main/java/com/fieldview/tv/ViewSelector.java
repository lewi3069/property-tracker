package com.fieldview.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Native, single-threaded view policy. All times are epoch milliseconds. */
public final class ViewSelector {
    public static final String AUTO = "auto", GRID = "grid", PIN = "pin";
    private final List<String> cameras;
    private final Map<String, List<String>> zones;
    private final Map<String, Motion> motions = new HashMap<>();
    private final Map<String, Horse> horses = new HashMap<>();
    private int capacity;
    private final int maxCapacity;
    private String mode = AUTO, pinned;
    private String defaultCamera;
    private boolean motionLayoutEight;
    private boolean fastMotion;
    public void setFastMotion(boolean value) { fastMotion = value; multiLayout.setFastMotion(value); }
    private boolean animalPriority;
    /** Per-device opt-in. Fresh activity carrying prefer_animals also enables it while that activity lasts. */
    public void setAnimalPriority(boolean value) { animalPriority = value; }
    private final Map<String, Double> videoAspects = new HashMap<>();
    public void setVideoAspect(String id, double aspect) {
        if (aspect > 0 && aspect < 100) videoAspects.put(id, aspect); else videoAspects.remove(id);
    }
    static boolean isFourByThree(double aspect) { return aspect >= 1.28 && aspect <= 1.40; }
    private boolean panoramic(String id) { return videoAspects.getOrDefault(id, 0.0) > 2.2; }
    private boolean multiMotionLayout;
    private final MultiMotionLayout multiLayout = new MultiMotionLayout();
    private Selection current;
    private long changedAt;
    private long lastMotionEndedAt = Long.MIN_VALUE;
    private static final long MOTION_CAMERA_DWELL_MS = 10_000, MOTION_QUIET_MS = 15_000;

    public ViewSelector(List<String> cameraIds, Map<String, List<String>> zoneCameras, int capacity) {
        this(cameraIds, zoneCameras, capacity, 9);
    }

    public ViewSelector(List<String> cameraIds, Map<String, List<String>> zoneCameras, int capacity, int maxCapacity) {
        if (maxCapacity < 1 || maxCapacity > 13) throw new IllegalArgumentException("Invalid playback limit");
        this.maxCapacity = maxCapacity;
        if (new LinkedHashSet<>(cameraIds).size() != cameraIds.size()) throw new IllegalArgumentException("Duplicate camera IDs");
        cameras = new ArrayList<>(cameraIds);
        zones = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : zoneCameras.entrySet()) zones.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        setCapacity(capacity);
    }

    public void setCapacity(int count) {
        if (count < 1 || count > 13) throw new IllegalArgumentException("Camera count must be 1–13");
        capacity = Math.min(count, maxCapacity);
        // A legacy layout override cannot change portrait Auto or reset its camera hold.
        if (portraitAuto > 0 && AUTO.equals(mode)) return;
        current = null;
        multiLayout.reset();
    }
    public int maxCapacity() { return maxCapacity; }
    public void setDefaultCamera(String id) { defaultCamera = id; }
    public void setMotionLayoutEight(boolean value) { motionLayoutEight = value; }
    public void setMultiMotionLayout(boolean value) { if (multiMotionLayout != value) multiLayout.reset(); multiMotionLayout = value; }
    private int portraitAuto;
    /**
     * Phone portrait Auto shows exactly 2 or 3 feeds within the device cap, up to that many active at once,
     * then the default camera and saved order. Layout overrides do not change it. Any other value restores the saved layout.
     */
    public void setPortraitAuto(int count) {
        int next = count == 2 || count == 3 ? count : 0;
        if (portraitAuto == next) return;
        portraitAuto = next; current = null; multiLayout.reset();
    }
    public int portraitAuto() { return portraitAuto; }

    /** Keep activity/location and a valid manual selection when the catalog is edited. */
    public void reconfigure(List<String> ids, Map<String, List<String>> mapping) {
        if (new LinkedHashSet<>(ids).size() != ids.size()) throw new IllegalArgumentException("Duplicate camera IDs");
        cameras.clear(); cameras.addAll(ids); zones.clear();
        for (Map.Entry<String, List<String>> entry : mapping.entrySet()) zones.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        motions.keySet().retainAll(cameras);
        videoAspects.keySet().retainAll(cameras);
        horses.entrySet().removeIf(entry -> !zones.containsKey(entry.getValue().zone));
        if (PIN.equals(mode) && !cameras.contains(pinned)) { mode = AUTO; pinned = null; }
        current = null;
        multiLayout.reset();
    }

    public boolean setMode(String next, String cameraId) {
        if (!AUTO.equals(next) && !GRID.equals(next) && !PIN.equals(next)) return false;
        if (PIN.equals(next) && !cameras.contains(cameraId)) return false;
        mode = next;
        pinned = PIN.equals(next) ? cameraId : null;
        current = null;
        multiLayout.reset();
        return true;
    }

    /** Browse the complete enabled catalog, independent of the grid's tile budget. */
    public boolean stepPinnedCamera(int direction) {
        if (!PIN.equals(mode) || cameras.isEmpty() || (direction != -1 && direction != 1)) return false;
        int index = cameras.indexOf(pinned);
        if (index < 0) return false;
        int next = (index + direction + cameras.size()) % cameras.size();
        if (next == index) return false;
        return setMode(PIN, cameras.get(next));
    }

    public boolean activity(String id, long now, long expiresAt) { return activity(id, now, expiresAt, false, false); }

    /** {@code animal} is this camera's current animal state; a refresh without it downgrades only this camera. */
    public boolean activity(String id, long now, long expiresAt, boolean animal, boolean preferAnimals) {
        if (!cameras.contains(id) || expiresAt <= now || expiresAt - now > 120_000) return false;
        Motion previous = motions.get(id);
        boolean continuing = previous != null && previous.expiresAt > now;
        // Heartbeats extend a detection, rather than making publishing order the motion priority.
        long triggeredAt = continuing ? previous.triggeredAt : now;
        long animalSince = !animal ? Long.MIN_VALUE : continuing && previous.animal ? previous.animalSince : now;
        motions.put(id, new Motion(triggeredAt, expiresAt, animal, animalSince, preferAnimals));
        return true;
    }

    public boolean clearActivity(String id, long now) {
        if (!cameras.contains(id)) return false;
        Motion removed = motions.remove(id);
        // Repeated off messages must not extend the quiet period. An already-expired
        // event ended at its deadline, even if we did not render while backgrounded.
        if (removed != null) lastMotionEndedAt = Math.max(lastMotionEndedAt, Math.min(now, removed.expiresAt));
        return true;
    }

    public boolean location(String horseId, String zone, long now, long observedAt) {
        if (horseId == null || horseId.trim().isEmpty() || horseId.length() > 80) return false;
        if (observedAt > now + 5_000 || observedAt <= now - 60_000) return false;
        Horse previous = horses.get(horseId);
        if (previous != null && observedAt <= previous.updatedAt) return false;
        if (!zones.containsKey(zone)) { horses.remove(horseId); return true; }
        horses.put(horseId, new Horse(zone, previous != null && previous.zone.equals(zone) ? previous.since : now, observedAt));
        return true;
    }

    public Selection snapshot(long now) {
        motions.entrySet().removeIf(entry -> {
            if (entry.getValue().expiresAt > now) return false;
            lastMotionEndedAt = Math.max(lastMotionEndedAt, entry.getValue().expiresAt);
            return true;
        });
        horses.entrySet().removeIf(entry -> now - entry.getValue().updatedAt >= 60_000);
        boolean preferAnimals = animalPriority;
        for (Motion motion : motions.values()) preferAnimals |= motion.preferAnimals;
        final boolean animals = preferAnimals;
        List<String> motionIds = new ArrayList<>(motions.keySet());
        // With animal priority, animal detections form a higher rank; each rank keeps newest-first order.
        motionIds.sort(Comparator.<String>comparingInt(id -> animals && motions.get(id).animal ? 0 : 1)
                .thenComparing(Comparator.<String>comparingLong(id -> motions.get(id).rankedSince(animals)).reversed())
                .thenComparing(id -> id));
        List<String> topIds = new ArrayList<>();
        if (animals) for (String id : motionIds) if (motions.get(id).animal) topIds.add(id);
        List<String> horseIds = new ArrayList<>(horses.keySet());
        Collections.sort(horseIds);
        LinkedHashSet<String> presence = new LinkedHashSet<>();
        for (String id : horseIds) {
            Horse horse = horses.get(id);
            if (now - horse.since >= 5_000) for (String camera : zones.get(horse.zone)) if (cameras.contains(camera)) presence.add(camera);
        }
        List<String> presenceIds = new ArrayList<>(presence);
        String reason;
        int priority;
        List<String> featured = new ArrayList<>();
        boolean portrait = portraitAuto > 0 && AUTO.equals(mode);
        int limit = portrait ? Math.min(portraitAuto, maxCapacity) : capacity;
        int featuredLimit = portrait ? limit : capacity == 13 ? 1 : Math.min(2, capacity);
        if (PIN.equals(mode)) { reason = PIN; priority = 100; featured.add(pinned); }
        else if (GRID.equals(mode)) { reason = GRID; priority = 100; }
        else if (!motionIds.isEmpty()) {
            reason = "activity"; featured.addAll(motionIds.subList(0, Math.min(featuredLimit, motionIds.size())));
            priority = activityPriority(featured, animals);
        }
        else if (!presenceIds.isEmpty()) { reason = "location"; priority = 10; featured.addAll(presenceIds.subList(0, Math.min(featuredLimit, presenceIds.size()))); }
        else { reason = "overview"; priority = 0; }

        boolean same = current != null && current.reason.equals(reason) && current.featured.equals(featured);
        List<String> eligible = current != null && current.reason.equals("activity") ? motionIds : presenceIds;
        boolean adaptive = !portrait && motionLayoutEight && capacity == 13 && cameras.size() >= 13 && AUTO.equals(mode);
        boolean activitySelected = current != null && "activity".equals(current.reason);
        // Rank what is shown by its live state, so a held camera whose animal cleared cannot block a new animal.
        int currentPriority = current == null ? Integer.MIN_VALUE : activitySelected ? activityPriority(current.featured, animals) : current.priority;
        // Keep the first detection immediate, but avoid cycling main decoders on
        // short motion/off bursts. Other layouts and explicit Grid/Pin stay immediate.
        boolean calmHold = adaptive && activitySelected && (motionIds.isEmpty()
                ? within(now, lastMotionEndedAt, MOTION_QUIET_MS)
                : priority <= currentPriority && within(now, changedAt, fastMotion ? 5_000 : MOTION_CAMERA_DWELL_MS));
        boolean hold = calmHold || ((!adaptive || !activitySelected) && current != null && !current.featured.isEmpty() && eligible.containsAll(current.featured)
                && priority <= currentPriority && within(now, changedAt, 8_000));
        if (!same && !hold) { current = new Selection(reason, priority, featured, Collections.emptyList(), mode); changedAt = now; }
        boolean motionEight = adaptive && "activity".equals(current.reason);
        int motionSlots = motionEight ? 1 : 0;
        List<String> selected = current.featured;
        if (motionEight && multiMotionLayout) {
            MultiMotionLayout.State layout = multiLayout.update(now, motionIds, current.featured, topIds);
            motionSlots = layout.slots; selected = layout.featured;
        } else multiLayout.reset();
        LinkedHashSet<String> ordered = new LinkedHashSet<>(selected);
        if (motionEight) ordered.addAll(motionIds);
        if (!PIN.equals(mode) && (portrait || capacity == 13) && cameras.contains(defaultCamera)) ordered.add(defaultCamera);
        if (!PIN.equals(mode)) ordered.addAll(cameras);
        List<String> visible = new ArrayList<>(ordered);
        int visibleLimit = motionSlots == 4 ? 4 : motionSlots == 3 ? 7 : motionSlots == 2 ? 10 : motionEight ? 8 : limit;
        if (motionSlots == 1 && !selected.isEmpty()) {
            String focus = selected.get(0);
            if (panoramic(focus)) visibleLimit = 5;
            else if (isFourByThree(videoAspects.getOrDefault(focus, 0.0))) visibleLimit = 11;
        }
        if (motionSlots == 2 && selected.size() >= 2) {
            int wide = (panoramic(selected.get(0)) ? 1 : 0) + (panoramic(selected.get(1)) ? 1 : 0);
            visibleLimit = wide == 2 ? 6 : wide == 1 ? 8 : 10;
        }
        String extraPreview = motionSlots == 2 && visibleLimit == 6 && visible.size() > 6 ? visible.get(6) : null;
        if (visible.size() > visibleLimit) visible = new ArrayList<>(visible.subList(0, visibleLimit));
        int shownPriority = "activity".equals(current.reason) ? activityPriority(selected, animals) : current.priority;
        return new Selection(current.reason, shownPriority, selected, visible, mode, motionSlots, extraPreview);
    }

    /** With animal priority, every leading animal camera raises the rank above ordinary activity. */
    private int activityPriority(List<String> ids, boolean animals) {
        int priority = 20;
        if (animals) for (String id : ids) {
            Motion motion = motions.get(id);
            if (motion == null || !motion.animal) break;
            priority++;
        }
        return priority;
    }

    private static boolean within(long now, long since, long duration) {
        return since != Long.MIN_VALUE && now >= since && now - since < duration;
    }

    private static final class Motion {
        final long triggeredAt, expiresAt, animalSince;
        final boolean animal, preferAnimals;
        Motion(long triggeredAt, long expiresAt, boolean animal, long animalSince, boolean preferAnimals) {
            this.triggeredAt = triggeredAt; this.expiresAt = expiresAt;
            this.animal = animal; this.animalSince = animalSince; this.preferAnimals = preferAnimals;
        }
        long rankedSince(boolean animals) { return animals && animal ? animalSince : triggeredAt; }
    }
    private static final class Horse {
        final String zone;
        final long since, updatedAt;
        Horse(String zone, long since, long updatedAt) { this.zone = zone; this.since = since; this.updatedAt = updatedAt; }
    }
    public static final class Selection {
        public final String reason, mode;
        public final int priority;
        public final boolean motionLayoutEight;
        public final int motionLayoutSlots;
        public final List<String> featured, visible;
        final String extraPreview;
        Selection(String reason, int priority, List<String> featured, List<String> visible, String mode) {
            this(reason, priority, featured, visible, mode, false);
        }
        Selection(String reason, int priority, List<String> featured, List<String> visible, String mode, boolean motionLayoutEight) {
            this(reason, priority, featured, visible, mode, motionLayoutEight ? 1 : 0);
        }
        Selection(String reason, int priority, List<String> featured, List<String> visible, String mode, int motionLayoutSlots) {
            this(reason, priority, featured, visible, mode, motionLayoutSlots, null);
        }
        private Selection(String reason, int priority, List<String> featured, List<String> visible, String mode,
                          int motionLayoutSlots, String extraPreview) {
            this.reason = reason; this.priority = priority; this.mode = mode;
            this.motionLayoutSlots = motionLayoutSlots;
            this.motionLayoutEight = motionLayoutSlots == 1;
            this.featured = Collections.unmodifiableList(new ArrayList<>(featured));
            this.visible = Collections.unmodifiableList(new ArrayList<>(visible));
            this.extraPreview = extraPreview;
        }
        Selection withExtraPreview() {
            List<String> expanded = new ArrayList<>(visible);
            expanded.add(extraPreview);
            return new Selection(reason, priority, featured, expanded, mode, motionLayoutSlots);
        }
    }
}
