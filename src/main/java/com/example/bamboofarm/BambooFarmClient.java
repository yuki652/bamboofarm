package com.example.bamboofarm;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** ม็อดฝั่ง client ล้วน: ลงเฉพาะในเครื่องผู้เล่น เซิร์ฟเวอร์ไม่ต้องมีม็อด */
public class BambooFarmClient implements ClientModInitializer {
	public static final String MOD_ID = "bamboofarm";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		// คำสั่งฝั่ง client: /set a, /set b, /plant start, /plant stop
		ClientCommandRegistrationCallback.EVENT.register(
				(dispatcher, registryAccess) -> BambooCommands.register(dispatcher));

		// stick (ทางเลือกเสริม)
		UseBlockCallback.EVENT.register(SurveyWand::onUseBlock);

		// ทุก tick ของ client: เดิน + ปลูก
		ClientTickEvents.START_CLIENT_TICK.register(BambooPlanter::tick);

		LOGGER.info("Bamboo Farm (client) loaded!");
	}
}
