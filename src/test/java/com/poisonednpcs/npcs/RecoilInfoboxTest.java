package com.poisonednpcs.npcs;

import com.poisonednpcs.PoisonedNPCsPlugin;
import java.awt.Color;
import net.runelite.api.*;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.kit.KitType;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.overlay.infobox.InfoBox;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class RecoilInfoboxTest {
    @Mock private Client client;
    @Mock private Player player;
    @Mock private NPC npc;
    @Mock private ItemContainer equipment;
    @Mock private ItemManager items;
    @Mock private InfoBoxManager boxes;
    @Mock private NPCTrackingService tracking;
    @InjectMocks private PoisonedNPCsPlugin plugin;
    private Opponent opponent;
    private int tick = 100;

    @Before
    public void setup() {
        when(client.getLocalPlayer()).thenReturn(player);
        when(client.getItemContainer(InventoryID.EQUIPMENT)).thenReturn(equipment);
        when(player.getWorldArea()).thenReturn(new WorldArea(10, 10, 1, 1, 0));
        when(npc.getWorldArea()).thenReturn(new WorldArea(11, 10, 1, 1, 0));
        when(npc.getInteracting()).thenReturn(player);
        PlayerComposition composition = mock(PlayerComposition.class);
        when(player.getPlayerComposition()).thenReturn(composition);
        when(composition.getEquipmentId(KitType.WEAPON)).thenReturn(ItemID.BONE_DAGGER_P);
        ItemComposition dagger = mock(ItemComposition.class);
        when(items.getItemComposition(ItemID.BONE_DAGGER_P)).thenReturn(dagger);
        when(dagger.getName()).thenReturn("Bone dagger(p)");
        opponent = new Opponent(npc, 50);
        when(tracking.getOpponent(npc.getIndex())).thenReturn(opponent);
        when(client.getTickCount()).thenAnswer(invocation -> tick);
        when(client.getSkillExperience(Skill.HITPOINTS)).thenReturn(1000);
        finishTick();
    }

    private void equip(EquipmentInventorySlot slot, int id) {
        when(equipment.getItem(slot.getSlotIdx())).thenReturn(new Item(id, 1));
    }

    private void splat(Actor actor, int type, int damage) {
        Hitsplat splat = mock(Hitsplat.class);
        when(splat.getAmount()).thenReturn(damage);
        when(splat.getHitsplatType()).thenReturn(type);
        HitsplatApplied event = new HitsplatApplied();
        event.setActor(actor);
        event.setHitsplat(splat);
        plugin.onHitsplatApplied(event);
    }

    private void damage(Actor actor, int amount) {
        splat(actor, HitsplatID.DAMAGE_ME, amount);
    }

    private void finishTick() {
        plugin.onGameTick(new GameTick());
        tick++;
    }

    private int pending() {
        return opponent.getHealthStatus().getHitTracker().getNumHits();
    }

    private InfoBox onlyBox() {
        ArgumentCaptor<InfoBox> box = ArgumentCaptor.forClass(InfoBox.class);
        verify(boxes).addInfoBox(box.capture());
        return box.getValue();
    }

    @Test
    public void ringOnlyDoesNotStartTimerEvenWhenNpcUpdateComesFirst() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(npc, 3);
        damage(player, 20);
        finishTick();
        assertEquals(0, pending());
        verify(boxes, never()).addInfoBox(any());
    }

    @Test
    public void allChargedSufferingVariantsSuppressRecoilOnFollowingTick() {
        for (int id : new int[]{ItemID.RING_OF_SUFFERING_R, ItemID.RING_OF_SUFFERING_RI,
                ItemID.RING_OF_SUFFERING_RI_25248, ItemID.RING_OF_SUFFERING_RI_26762}) {
            equip(EquipmentInventorySlot.RING, id);
            splat(player, HitsplatID.DAMAGE_MAX_ME, 10);
            finishTick();
            damage(npc, 2);
            finishTick();
        }
        assertEquals(0, pending());
        verify(boxes, never()).addInfoBox(any());
    }

    @Test
    public void echoBootsOnlyDoNotStartTimer() {
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        damage(player, 20);
        damage(npc, 1);
        finishTick();
        assertEquals(0, pending());
        verify(boxes, never()).addInfoBox(any());
    }

    @Test
    public void simultaneousOneDamageDaggerRingAndBootSplatsCountOnce() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_SUFFERING_RI);
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        damage(npc, 1);
        damage(player, 5);
        damage(npc, 1);
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
        assertEquals(Color.YELLOW, onlyBox().getTextColor());
        damage(player, 5);
        damage(npc, 1);
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
        onlyBox();
    }

    @Test
    public void bootsOutOfRangeDoNotSwallowOneDamageDagger() {
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        when(npc.getWorldArea()).thenReturn(new WorldArea(13, 10, 1, 1, 0));
        damage(player, 8);
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void successfulAttackStillCountsWhenEquippedBootsDoNotProc() {
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        when(player.getInteracting()).thenReturn(npc);
        when(client.getSkillExperience(Skill.HITPOINTS)).thenReturn(1001);
        finishTick();
        damage(player, 8);
        damage(npc, 1);
        for (int i = 0; i < 4; i++) {
            finishTick();
        }
        assertEquals(1, pending());
        assertEquals(Color.YELLOW, onlyBox().getTextColor());
    }

    @Test
    public void daggerOnlyStillCountsWhileBothItemsAreWorn() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_SUFFERING_R);
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void unchargedSufferingDoesNotSuppressDamage() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_SUFFERING);
        damage(player, 15);
        damage(npc, 2);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void maxHitWithRecoilGearCounts() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(player, 5);
        splat(npc, HitsplatID.DAMAGE_MAX_ME, 1);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void poisonStartsGreenTimerAndRecoilCannotExtendIt() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(player, 49);
        damage(npc, 5);
        splat(npc, HitsplatID.POISON, 5);
        finishTick();
        assertEquals(Color.GREEN, onlyBox().getTextColor());
        damage(player, 8);
        damage(npc, 1);
        finishTick();
        assertEquals(0, pending());
        assertEquals(Color.GREEN, onlyBox().getTextColor());
    }

    @Test
    public void expiredIncomingHitDoesNotSuppressLaterDagger() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(player, 8);
        finishTick();
        finishTick();
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void breakingRingStillSuppressesItsLastHitAfterTheSlotEmpties() {
        damage(player, 10);
        damage(npc, 2);
        ChatMessage message = mock(ChatMessage.class);
        when(message.getType()).thenReturn(ChatMessageType.GAMEMESSAGE);
        when(message.getMessage()).thenReturn("<col=ff0000>Your Ring of Recoil has shattered.</col>");
        plugin.onChatMessage(message);
        finishTick();
        assertEquals(0, pending());
        verify(boxes, never()).addInfoBox(any());
    }

    @Test
    public void xpForDelayedWeaponHitDoesNotTurnEarlierRecoilIntoSecondTimerEntry() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        when(player.getInteracting()).thenReturn(npc);
        when(client.getSkillExperience(Skill.HITPOINTS)).thenReturn(1005);
        damage(player, 8);
        damage(npc, 1);
        finishTick();
        verify(boxes, never()).addInfoBox(any());
        damage(npc, 4);
        finishTick();
        assertEquals(Color.YELLOW, onlyBox().getTextColor());
        for (int i = 0; i < 4; i++) {
            finishTick();
        }
        assertEquals(1, pending());
    }

    @Test
    public void echoPulseOnTwoNearbyAttackersStillLeavesOneDaggerHit() {
        NPC second = mock(NPC.class);
        when(second.getInteracting()).thenReturn(player);
        when(second.getWorldArea()).thenReturn(new WorldArea(9, 10, 1, 1, 0));
        when(second.getIndex()).thenReturn(1);
        Opponent otherOpponent = new Opponent(second, 50);
        when(tracking.getOpponent(1)).thenReturn(otherOpponent);
        equip(EquipmentInventorySlot.BOOTS, ItemID.ECHO_BOOTS);
        damage(player, 8);
        damage(second, 1);
        damage(npc, 1);
        damage(npc, 1);
        finishTick();
        assertEquals(0, otherOpponent.getHealthStatus().getHitTracker().getNumHits());
        assertEquals(1, pending());
        onlyBox();
    }

    @Test
    public void ringReturnOnSecondAttackerDoesNotTakeDaggerHitFromActiveTarget() {
        NPC second = mock(NPC.class);
        when(second.getInteracting()).thenReturn(player);
        when(second.getWorldArea()).thenReturn(new WorldArea(9, 10, 1, 1, 0));
        when(second.getIndex()).thenReturn(1);
        Opponent otherOpponent = new Opponent(second, 50);
        when(tracking.getOpponent(1)).thenReturn(otherOpponent);
        when(player.getInteracting()).thenReturn(npc);
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(npc, 1);
        damage(player, 8);
        damage(second, 1);
        finishTick();
        assertEquals(1, pending());
        assertEquals(0, otherOpponent.getHealthStatus().getHitTracker().getNumHits());
        onlyBox();
    }

    @Test
    public void lastSufferingChargeCanDepleteBeforeTheDamageUpdate() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_SUFFERING_RI);
        finishTick();
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_SUFFERING_I);
        damage(player, 11);
        damage(npc, 2);
        finishTick();
        assertEquals(0, pending());
        damage(player, 11);
        damage(npc, 2);
        finishTick();
        assertEquals(1, pending());
    }

    @Test
    public void worldHopDropsUnmatchedIncomingHit() {
        equip(EquipmentInventorySlot.RING, ItemID.RING_OF_RECOIL);
        damage(player, 8);
        GameStateChanged event = new GameStateChanged();
        event.setGameState(GameState.HOPPING);
        plugin.onGameStateChanged(event);
        damage(npc, 1);
        finishTick();
        assertEquals(1, pending());
    }
}
