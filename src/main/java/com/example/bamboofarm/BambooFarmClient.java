package com.example.bamboofarm;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class BambooFarmClient implements ClientModInitializer {
    public static final String MOD_ID = "bamboofarm";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess) -> BambooCommands.register(dispatcher));

        UseBlockCallback.EVENT.register(SurveyWand::onUseBlock);

        ClientTickEvents.START_CLIENT_TICK.register(BambooPlanter::tick);

        BambooUi.init();
        BambooHighlight.init();
        BambooProgress.init();
        AutoStock.init();
        PlantSpeed.init();

        LOGGER.info("Bamboo Farm (client) loaded!");
    }
}
