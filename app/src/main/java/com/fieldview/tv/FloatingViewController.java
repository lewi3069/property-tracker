package com.fieldview.tv;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A floating session's chosen default plus temporary camera-motion overrides. */
public final class FloatingViewController {
    private final Set<String> cameras;
    private final Map<String, Motion> motions = new LinkedHashMap<>();
    private String defaultCamera, current;
    private long sequence;
    private boolean animalPriority;

    public FloatingViewController(List<String> enabledCameras, String selected) {
        cameras = new LinkedHashSet<>(enabledCameras);
        if (!cameras.contains(selected)) throw new IllegalArgumentException("Unknown default camera");
        defaultCamera = selected; current = selected;
    }

    public boolean contains(String id) { return cameras.contains(id); }
    public String defaultCamera() { return defaultCamera; }
    /** Per-device opt-in. Fresh activity carrying prefer_animals also enables it while that activity lasts. */
    public void setAnimalPriority(boolean value) { animalPriority = value; }

    public boolean selectDefault(String id) {
        if (!cameras.contains(id)) return false;
        defaultCamera = id; current = id; motions.clear();
        return true;
    }

    public boolean activity(String id, boolean active, long now, long expiresAt) {
        return activity(id, active, now, expiresAt, false, false);
    }

    /** {@code animal} is this camera's current animal state; a refresh without it downgrades only this camera. */
    public boolean activity(String id, boolean active, long now, long expiresAt, boolean animal, boolean preferAnimals) {
        if (!cameras.contains(id) || expiresAt <= now || expiresAt - now > 120_000) return false;
        if (!active) { motions.remove(id); return true; }
        Motion previous = motions.get(id);
        boolean continuing = previous != null && previous.until > now;
        long order = continuing ? previous.order : ++sequence;
        long animalOrder = !animal ? 0 : continuing && previous.animal ? previous.animalOrder : ++sequence;
        motions.put(id, new Motion(order, expiresAt, animal, animalOrder, preferAnimals));
        return true;
    }

    public String camera(long now) {
        motions.entrySet().removeIf(entry -> entry.getValue().until <= now);
        boolean ranked = animalPriority, animals = false;
        for (Motion motion : motions.values()) ranked |= motion.preferAnimals;
        if (ranked) for (Motion motion : motions.values()) animals |= motion.animal;
        // With animal priority, only animal detections compete. An animal on the default camera
        // therefore outranks ordinary activity elsewhere, but not another camera's animal.
        Motion shown = motions.get(current);
        // Keep an active override stable: heartbeat refreshes do not bounce between cameras.
        if (!current.equals(defaultCamera) && shown != null && (!animals || shown.animal)) return current;
        String candidate = defaultCamera; long newest = Long.MIN_VALUE;
        for (Map.Entry<String, Motion> entry : motions.entrySet()) {
            Motion motion = entry.getValue();
            if (entry.getKey().equals(defaultCamera) || (animals && !motion.animal)) continue;
            long order = animals ? motion.animalOrder : motion.order;
            if (order > newest) { candidate = entry.getKey(); newest = order; }
        }
        current = candidate;
        return current;
    }

    private static final class Motion {
        final long order, until, animalOrder;
        final boolean animal, preferAnimals;
        Motion(long order, long until, boolean animal, long animalOrder, boolean preferAnimals) {
            this.order = order; this.until = until;
            this.animal = animal; this.animalOrder = animalOrder; this.preferAnimals = preferAnimals;
        }
    }
}
