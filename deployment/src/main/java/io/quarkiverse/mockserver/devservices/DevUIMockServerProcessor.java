package io.quarkiverse.mockserver.devservices;

import java.util.Map;

import io.quarkus.deployment.IsLocalDevelopment;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Consume;
import io.quarkus.deployment.builditem.DevServicesResultBuildItem;
import io.quarkus.deployment.dev.devservices.DevServicesConfig;
import io.quarkus.devui.spi.page.CardPageBuildItem;
import io.quarkus.devui.spi.page.Page;

public class DevUIMockServerProcessor {

    private static final String DEV_SERVICES_CONFIG_JSON_RPC_METHOD = "devui-dev-services:devServicesConfig";

    @BuildStep(onlyIf = { MockServerDevServiceEnabled.class, DevServicesConfig.Enabled.class,
            IsLocalDevelopment.class })
    @Consume(DevServicesResultBuildItem.class)
    public CardPageBuildItem pages() {
        CardPageBuildItem cardPageBuildItem = new CardPageBuildItem();

        Map<String, String> params = Map.of(
                "name", DevServicesMockServerProcessor.FEATURE_NAME,
                "configKey", DevServicesMockServerProcessor.DEV_SERVICE_DASHBOARD_URL);

        cardPageBuildItem.addPage(Page.externalPageBuilder("Dashboard")
                .dynamicUrlJsonRPCMethodName(DEV_SERVICES_CONFIG_JSON_RPC_METHOD, params)
                .isHtmlContent()
                .icon("font-awesome-solid:sliders"));

        cardPageBuildItem.addPage(Page.externalPageBuilder("External dashboard")
                .dynamicUrlJsonRPCMethodName(DEV_SERVICES_CONFIG_JSON_RPC_METHOD, params)
                .doNotEmbed()
                .icon("font-awesome-solid:share-from-square"));

        return cardPageBuildItem;
    }
}
