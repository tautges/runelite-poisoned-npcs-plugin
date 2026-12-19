package com.poisonednpcs;

import com.google.common.base.Predicates;
import com.google.inject.Provides;
import com.poisonednpcs.combat.Hit;
import com.poisonednpcs.combat.Weapon;
import com.poisonednpcs.health.PoisonWatchTimer;
import com.poisonednpcs.npcs.NPCTrackingService;
import com.poisonednpcs.npcs.NPCUtils;
import com.poisonednpcs.npcs.Opponent;
import com.poisonednpcs.npcs.OpponentCuller;
import com.poisonednpcs.poison.PoisonType;
import com.poisonednpcs.util.ArrayUtils;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.kit.KitType;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;

import javax.inject.Inject;
import java.util.Optional;

/**
 * Displays the poison status of NPCs which are interacting with the client's player. If the player has hit an NPC with
 * a poisoned weapon, the plugin will display via an info box the time until the next possible moment at which poison
 * may begin to splat. In the event that the NPC is confirmed to be poisoned (by observing a poison splat), the plugin
 * will instead track the time until the next poison splat, the damage that splat will occur, and the total amount of
 * remaining damage that sequence of poison will cause.
 *
 * Because the application of poison is not indicated by the client or the game, the plugin can only guess and confirm
 * when poison splats will occur. Only by eventually observing those poison splats can applied poison be confirmed.
 *
 * The plugin also includes an optional overlay, hidden by default, which will display the time until the next possible
 * poison or the next poison splat directly over the relevant NPC's head. Other configurable parameters, hidden by
 * default, allow the next poison splat damage and total poison damage remaining to be included in the overlay.
 */
@Slf4j
@PluginDescriptor(
	name = "Poisoned NPCs"
)
public class PoisonedNPCsPlugin extends Plugin {

	/**
	 * The maximum distance to an NPC, in discrete local coordinates, at which the plugin should still observe that NPC.
	 */
	private static final int MAX_RENDER_DISTANCE = 1700;

	private final RecoilTracker recoil = new RecoilTracker();
	private int lastHitpointsXp = -1;
	private int previousRing = -1;

	@Inject
	private Client client;

	// TODO: try to remove this and see if it will works
	@Inject
	private PoisonedNPCsConfig config;

	@Inject
	private PoisonedNPCsOverlay poisonedNPCsOverlay;

	@Inject
	private NPCTrackingService npcTrackingService;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private InfoBoxManager infoBoxManager;

	@Inject
	private ItemManager itemManager;

	@Override
	protected void startUp() {
		overlayManager.add(poisonedNPCsOverlay);
	}

	@Override
	protected void shutDown() {
		clearPendingHits();
		overlayManager.remove(poisonedNPCsOverlay);
		infoBoxManager.removeIf(t -> t instanceof PoisonWatchTimer);
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied hitsplatApplied) {
		Actor actor = hitsplatApplied.getActor();
		Player player = client.getLocalPlayer();
		if (player == null) {
			return;
		}
		Hitsplat splat = hitsplatApplied.getHitsplat();
		int type = splat.getHitsplatType();
		if (actor == player && (type == HitsplatID.DAMAGE_ME || type == HitsplatID.DAMAGE_MAX_ME)) {
			ItemContainer equipment = client.getItemContainer(InventoryID.EQUIPMENT);
			if (equipment != null) {
				Item ring = equipment.getItem(EquipmentInventorySlot.RING.getSlotIdx());
				Item boots = equipment.getItem(EquipmentInventorySlot.BOOTS.getSlotIdx());
				recoil.tookDamage(client.getTickCount(), splat.getAmount(),
					ring != null && (RecoilTracker.isRecoilRing(ring.getId())
						|| RecoilTracker.usedLastCharge(previousRing, ring.getId())),
					boots != null && boots.getId() == ItemID.ECHO_BOOTS);
			}
			return;
		}
		if (!(actor instanceof NPC)) {
			return;
		}
		NPC npc = (NPC) actor;
		if (type == HitsplatID.POISON) {
			recoil.add(npc, new Hit(Optional.empty(), splat), false, false);
		} else if (type == HitsplatID.DAMAGE_ME || type == HitsplatID.DAMAGE_MAX_ME) {
			boolean canRecoil = type == HitsplatID.DAMAGE_ME && npc.getInteracting() == player;
			boolean inBootRange = canRecoil && npc.getWorldArea().distanceTo(player.getWorldArea()) <= 1;
			recoil.add(npc, new Hit(Optional.of(getWieldedWeapon()), splat), canRecoil, inBootRange);
		}
	}

	private void recordHit(NPC npc, Hit hit) {
		npcTrackingService.enterCombat(npc);
		Opponent opponent = npcTrackingService.getOpponent(NPCUtils.getIdentifier(npc));
		boolean isActiveTimer = opponent.getHealthStatus().isActive();

		if (hit.getHitsplat().getHitsplatType() == HitsplatID.POISON) {
			opponent.getHealthStatus().getPoisonTracker().registerPoisonSplat(hit);
		} else {
			opponent.getHealthStatus().getHitTracker().trackHit(hit);
		}

		// if a timer wasn't active before but should be now, set one up now that we're interested
		if (!isActiveTimer && opponent.getHealthStatus().isActive()) {
			PoisonWatchTimer poisonWatchTimer = new PoisonWatchTimer(opponent, itemManager.getImage(ItemID.POISON), this);
			infoBoxManager.addInfoBox(poisonWatchTimer);
		}
		// Hacky way to update the timer tooltip to be informative only on updated hits. This predicate will always
		// return false. It is designed to find the correct timer amid all info boxes and update its tooltip only. The
		// alternative to this is to keep references to timers mapped to opponents, which would interfere with culling
		// timers by the timers' own judgment at the correct times (since garbage collection wouldn't sweep up).
		infoBoxManager.removeIf(PoisonWatchTimer.updateTooltip(opponent));
	}

	@Subscribe
	public void onGameTick(GameTick gameTick) {
		Player player = client.getLocalPlayer();
		if (player == null) {
			clearPendingHits();
			return;
		}
		int tick = client.getTickCount();
		int xp = client.getSkillExperience(Skill.HITPOINTS);
		if (lastHitpointsXp >= 0 && xp > lastHitpointsXp && player.getInteracting() instanceof NPC) {
			recoil.gainedHitpointsXp(tick, (NPC) player.getInteracting());
		}
		lastHitpointsXp = xp;
		ItemContainer equipment = client.getItemContainer(InventoryID.EQUIPMENT);
		Item ring = equipment == null ? null : equipment.getItem(EquipmentInventorySlot.RING.getSlotIdx());
		previousRing = ring == null ? -1 : ring.getId();
		recoil.finishTick(tick, player.getInteracting(), this::recordHit);

		// On every game tick, we cull from our combat tracker any NPC's which have become irrelevant.

		final LocalPoint playerLocation = player.getLocalLocation();

		OpponentCuller culler = OpponentCuller.newBuilder()
			.add(opponent -> opponent.getNPC().isDead())
			// cull any opponents that are not loaded in the current scene
			.add(opponent -> !opponent.getNPC().getLocalLocation().isInScene())
			// cull any opponents that are too far away on the screen (we wouldn't see their hitsplats anyway)
			// TODO: this last condition isn't perfect; we can still have issues; can't tell when the hitsplats are visible
			.add(opponent -> playerLocation.distanceTo(opponent.getNPC().getLocalLocation()) > MAX_RENDER_DISTANCE)
			// poison wears off the instant the NPC stops interacting with the player
			.add(opponent -> !client.getLocalPlayer().equals(opponent.getNPC().getInteracting()))
			.build();

		// cull from both the overlay (through the tracking service) and from the info boxes
		npcTrackingService.cullIf(culler);
		infoBoxManager.removeIf(PoisonWatchTimer.cullOpponents(culler));
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event) {
		if (event.getGameState() != GameState.LOGGED_IN) {
			clearPendingHits();
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage event) {
		if ((event.getType() == ChatMessageType.GAMEMESSAGE || event.getType() == ChatMessageType.SPAM)
				&& event.getMessage().contains("Your Ring of Recoil has shattered.")) {
			recoil.ringShattered(client.getTickCount());
		}
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned event) {
		recoil.forget(event.getNpc());
	}

	private void clearPendingHits() {
		lastHitpointsXp = -1;
		previousRing = -1;
		recoil.clear();
	}

	@Provides
	PoisonedNPCsConfig provideConfig(ConfigManager configManager) {
		return configManager.getConfig(PoisonedNPCsConfig.class);
	}

	/** Retrieves a {@link Weapon} representation of the weapon currently wielded by the client's local player. */
	private Weapon getWieldedWeapon() {
		int weaponId = client.getLocalPlayer().getPlayerComposition().getEquipmentId(KitType.WEAPON);
		ItemComposition weaponComposition = itemManager.getItemComposition(weaponId);

		// Both here and below, we determine the poison level of the weapon by regex'ing against the weapon's name
		for (PoisonType type : ArrayUtils.filter(PoisonType.values(), PoisonType::isMelee)) {
			if (type.getWeaponRegex().matcher(weaponComposition.getName()).find()) {
				return new Weapon(weaponId, Optional.of(type));
			}
		}

		ItemContainer itemContainer = client.getItemContainer(InventoryID.EQUIPMENT);
		Item[] items = itemContainer != null ? itemContainer.getItems() : new Item[0];

		if (items.length > EquipmentInventorySlot.AMMO.getSlotIdx()) {
			final Item ammo = items[EquipmentInventorySlot.AMMO.getSlotIdx()];
			final ItemComposition ammoComposition = itemManager.getItemComposition(ammo.getId());
			for (PoisonType type : ArrayUtils.filter(PoisonType.values(), Predicates.not(PoisonType::isMelee))) {
				if (type.getWeaponRegex().matcher(ammoComposition.getName()).find()) {
					return new Weapon(weaponId, Optional.of(type));
				}
			}
		}

		// We didn't find poison, so treat the weapon as unpoisoned
		return new Weapon(weaponId, Optional.empty());
	}
}
