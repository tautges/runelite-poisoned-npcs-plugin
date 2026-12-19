package com.poisonednpcs;

import com.poisonednpcs.combat.Hit;
import net.runelite.api.Actor;
import net.runelite.api.HitsplatID;
import net.runelite.api.ItemID;
import net.runelite.api.NPC;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/** Recoil uses the same hitsplat as a weapon. Resolve individual hits after both actor updates arrive. */
final class RecoilTracker {
    private static final int MAX_WEAPON_TRAVEL_TICKS = 4;
    private final List<IncomingHit> incoming = new ArrayList<>();
    private final List<NpcHit> pending = new ArrayList<>();
    private final List<Attack> attacks = new ArrayList<>();
    private int shatterTick = -1;

    static boolean isRecoilRing(int id) {
        switch (id) {
            case ItemID.RING_OF_RECOIL:
            case ItemID.RING_OF_SUFFERING_R:
            case ItemID.RING_OF_SUFFERING_RI:
            case ItemID.RING_OF_SUFFERING_RI_25248:
            case ItemID.RING_OF_SUFFERING_RI_26762:
                return true;
            default:
                return false;
        }
    }

    // The last charge can change the worn item's ID before the damage update.
    static boolean usedLastCharge(int previous, int current) {
        switch (previous) {
            case ItemID.RING_OF_SUFFERING_R:
                return current == ItemID.RING_OF_SUFFERING;
            case ItemID.RING_OF_SUFFERING_RI:
                return current == ItemID.RING_OF_SUFFERING_I;
            case ItemID.RING_OF_SUFFERING_RI_25248:
                return current == ItemID.RING_OF_SUFFERING_I_25246;
            case ItemID.RING_OF_SUFFERING_RI_26762:
                return current == ItemID.RING_OF_SUFFERING_I_26761;
            default:
                return false;
        }
    }

    void tookDamage(int tick, int damage, boolean ring, boolean boots) {
        if (damage > 0) {
            incoming.add(new IncomingHit(tick, damage, ring, boots));
        }
    }

    void ringShattered(int tick) {
        shatterTick = tick;
    }

    void gainedHitpointsXp(int tick, NPC target) {
        attacks.add(new Attack(tick, target));
    }

    void add(NPC npc, Hit hit, boolean canRecoil, boolean inBootRange) {
        pending.add(new NpcHit(npc, hit, canRecoil, inBootRange));
    }

    void finishTick(int tick, Actor playerTarget, BiConsumer<NPC, Hit> recordHit) {
        incoming.removeIf(hit -> hit.tick < tick - 1);
        // The equipment update can remove a broken ring before its final hitsplat arrives.
        if (shatterTick == tick) {
            for (IncomingHit source : incoming) {
                if (source.tick == tick) {
                    source.ring = true;
                    break;
                }
            }
        }
        // In multi, spend a ring return on an off-target attacker before a same-sized splat
        // on the NPC the player is actively attacking. Keep delivery in observation order.
        for (NpcHit hit : pending) {
            if (hit.npc != playerTarget) {
                hit.matched = isRecoil(hit, tick);
            }
        }
        for (NpcHit hit : pending) {
            if (hit.matched || (hit.npc == playerTarget && isRecoil(hit, tick))) {
                // A disabled effect or immune NPC can make a weapon hit look exactly like recoil.
                // Save a candidate only when there is separate evidence of a successful attack.
                for (Attack attack : attacks) {
                    if (attack.target == hit.npc && attack.candidate == null) {
                        attack.candidate = hit.hit;
                        break;
                    }
                }
            } else {
                if (hit.hit.getHitsplat().getHitsplatType() != HitsplatID.POISON) {
                    Iterator<Attack> it = attacks.iterator();
                    while (it.hasNext()) {
                        if (it.next().target == hit.npc) {
                            it.remove();
                            break;
                        }
                    }
                }
                recordHit.accept(hit.npc, hit.hit);
            }
        }
        pending.clear();

        // XP may arrive before the weapon splat. Give a delayed shot time to resolve before
        // using an ambiguous hit. Keep its original timestamp for the poison countdown.
        Iterator<Attack> it = attacks.iterator();
        while (it.hasNext()) {
            Attack attack = it.next();
            if (tick - attack.tick >= MAX_WEAPON_TRAVEL_TICKS) {
                if (attack.candidate != null && !attack.target.isDead()) {
                    recordHit.accept(attack.target, attack.candidate);
                }
                it.remove();
            }
        }
    }

    private boolean isRecoil(NpcHit hit, int tick) {
        if (hit.canRecoil) {
            for (IncomingHit source : incoming) {
                if (source.match(hit, tick)) {
                    return true;
                }
            }
        }
        return false;
    }

    void forget(NPC npc) {
        pending.removeIf(hit -> hit.npc == npc);
        attacks.removeIf(attack -> attack.target == npc);
    }

    void clear() {
        pending.clear();
        incoming.clear();
        attacks.clear();
        shatterTick = -1;
    }

    private static final class IncomingHit {
        final int tick;
        final int ringDamage;
        boolean ring;
        final Set<NPC> bootTargets;
        int bootPulseTick = -1;

        IncomingHit(int tick, int damage, boolean ring, boolean boots) {
            this.tick = tick;
            this.ringDamage = 1 + damage / 10;
            this.ring = ring;
            this.bootTargets = boots ? new HashSet<>() : null;
        }

        boolean match(NpcHit hit, int currentTick) {
            int amount = hit.hit.getHitsplat().getAmount();
            // At most one boot splat per nearby attacker in a pulse, and one ring splat per incoming hit.
            if (bootTargets != null && hit.inBootRange && amount == 1
                    && (bootPulseTick == -1 || bootPulseTick == currentTick) && bootTargets.add(hit.npc)) {
                bootPulseTick = currentTick;
                return true;
            }
            if (ring && amount == ringDamage) {
                ring = false;
                return true;
            }
            return false;
        }
    }

    private static final class Attack {
        final int tick;
        final NPC target;
        Hit candidate;

        Attack(int tick, NPC target) {
            this.tick = tick;
            this.target = target;
        }
    }

    private static final class NpcHit {
        final NPC npc;
        final Hit hit;
        final boolean canRecoil;
        final boolean inBootRange;
        boolean matched;

        NpcHit(NPC npc, Hit hit, boolean canRecoil, boolean inBootRange) {
            this.npc = npc;
            this.hit = hit;
            this.canRecoil = canRecoil;
            this.inBootRange = inBootRange;
        }
    }
}
