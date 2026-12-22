package io.quarkiverse.mockserver.devservices;

import static io.quarkus.runtime.LaunchMode.DEVELOPMENT;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Properties;

import org.jboss.logging.Logger;
import org.testcontainers.containers.BindMode;
import org.testcontainers.mockserver.MockServerContainer;
import org.testcontainers.utility.DockerImageName;

import io.quarkiverse.mockserver.runtime.MockServerConfig;
import io.quarkus.deployment.IsDevServicesSupportedByLaunchMode;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.DevServicesComposeProjectBuildItem;
import io.quarkus.deployment.builditem.DevServicesResultBuildItem;
import io.quarkus.deployment.builditem.DevServicesSharedNetworkBuildItem;
import io.quarkus.deployment.builditem.DockerStatusBuildItem;
import io.quarkus.deployment.builditem.LaunchModeBuildItem;
import io.quarkus.deployment.dev.devservices.DevServicesConfig;
import io.quarkus.devservices.common.ConfigureUtil;
import io.quarkus.devservices.common.ContainerAddress;
import io.quarkus.devservices.common.ContainerLocator;
import io.quarkus.devservices.common.StartableContainer;
import io.quarkus.runtime.LaunchMode;

public class DevServicesMockServerProcessor {

    private static final Logger log = Logger.getLogger(DevServicesMockServerProcessor.class);

    /**
     * Label to add to shared Dev Service for MockServer running in containers.
     * This allows other applications to discover the running service and use it instead of starting a new instance.
     */
    private static final String DEV_SERVICE_LABEL = "quarkus-dev-service-mockserver";
    private static final int MOCKSERVER_EXPOSED_PORT = MockServerContainer.PORT;

    private static final ContainerLocator containerLocator = new ContainerLocator(DEV_SERVICE_LABEL, MOCKSERVER_EXPOSED_PORT);

    static final String FEATURE_NAME = "mock-server";

    private static final String DEFAULT_MOCKSERVER_CONTAINER_IMAGE = "mockserver/mockserver";

    static final String VERSION_RESOURCE = "mockserver-version.properties";

    static final String VERSION_KEY = "mockserver.version";

    // Filled from the mockserver-client.version Maven property so client and server image stay aligned
    static final String DEFAULT_MOCKSERVER_VERSION = loadDefaultVersion();

    static final DockerImageName MOCKSERVER_IMAGE_NAME = DockerImageName.parse(DEFAULT_MOCKSERVER_CONTAINER_IMAGE)
            .withTag(DEFAULT_MOCKSERVER_VERSION);

    @BuildStep(onlyIf = { DevServicesConfig.Enabled.class, IsDevServicesSupportedByLaunchMode.class })
    public DevServicesResultBuildItem startMockServerContainers(LaunchModeBuildItem launchMode,
            DockerStatusBuildItem dockerStatusBuildItem,
            List<DevServicesSharedNetworkBuildItem> devServicesSharedNetworkBuildItem,
            DevServicesComposeProjectBuildItem composeProjectBuildItem,
            MockServerBuildTimeConfig config,
            DevServicesConfig devServicesConfig) {

        MockServerBuildTimeConfig.DevServiceConfiguration currentDevServicesConfiguration = config.defaultDevService();
        DevMockServerServicesConfig mockServerDevServicesConfig = currentDevServicesConfiguration.devservices();

        if (!mockServerDevServicesConfig.enabled()) {
            // explicitly disabled
            log.debug("Not starting devservices for mockserver as it has been disabled in the config");
            return null;
        }

        if (!dockerStatusBuildItem.isContainerRuntimeAvailable()) {
            log.warnf("Please configure '%s' or get a working MockServer instance", MockServerConfig.ENDPOINT);
            return null;
        }

        LaunchMode mode = launchMode.getLaunchMode();
        boolean useSharedNetwork = DevServicesSharedNetworkBuildItem.isSharedNetworkRequired(devServicesConfig,
                devServicesSharedNetworkBuildItem);

        Optional<ContainerAddress> sharedContainer = containerLocator.locateContainer(
                mockServerDevServicesConfig.serviceName(), mockServerDevServicesConfig.shared(), mode);
        if (sharedContainer.isPresent()) {
            ContainerAddress containerAddress = sharedContainer.get();
            String endpoint = String.format("http://%s:%d", containerAddress.getHost(), containerAddress.getPort());
            return DevServicesResultBuildItem.discovered()
                    .feature(FEATURE_NAME)
                    .containerId(containerAddress.getId())
                    .config(Map.of(
                            MockServerConfig.HOST, containerAddress.getHost(),
                            MockServerConfig.PORT, "" + containerAddress.getPort(),
                            MockServerConfig.CLIENT_HOST, containerAddress.getHost(),
                            MockServerConfig.CLIENT_PORT, "" + containerAddress.getPort(),
                            MockServerConfig.ENDPOINT, endpoint,
                            MockServerConfig.DASHBOARD_URL, endpoint + "/mockserver/dashboard"))
                    .build();
        }

        DockerImageName dockerImageName = MOCKSERVER_IMAGE_NAME;
        if (mockServerDevServicesConfig.imageName().isPresent()) {
            dockerImageName = DockerImageName.parse(mockServerDevServicesConfig.imageName().get())
                    .asCompatibleSubstituteFor(DEFAULT_MOCKSERVER_CONTAINER_IMAGE);
        }
        DockerImageName resolvedDockerImageName = dockerImageName;

        return DevServicesResultBuildItem.owned()
                .feature(FEATURE_NAME)
                .serviceName(mockServerDevServicesConfig.serviceName())
                .serviceConfig(mockServerDevServicesConfig)
                .startable(() -> new MockServerStartable(resolvedDockerImageName, mockServerDevServicesConfig, mode,
                        composeProjectBuildItem.getDefaultNetworkId(), useSharedNetwork))
                .configProvider(MockServerStartable::getConfig)
                .build();
    }

    private static class MockServerStartable extends StartableContainer<QuarkusPortMockServerContainer> {

        private final DevMockServerServicesConfig devServicesConfig;

        public MockServerStartable(DockerImageName dockerImageName, DevMockServerServicesConfig devServicesConfig,
                LaunchMode launchMode, String defaultNetworkId, boolean useSharedNetwork) {
            super(new QuarkusPortMockServerContainer(dockerImageName, devServicesConfig.port(),
                    launchMode == DEVELOPMENT ? devServicesConfig.serviceName() : null, defaultNetworkId, useSharedNetwork),
                    container -> container.getDevHost() + ":" + container.getDevPort());
            this.devServicesConfig = devServicesConfig;
        }

        @Override
        public void start() {
            QuarkusPortMockServerContainer container = getContainer();

            // enabled or disable container logs
            if (devServicesConfig.log()) {
                container.withLogConsumer(ContainerLogger.create(devServicesConfig.serviceName()));
            }

            // Add mockserver configuration properties file
            if (devServicesConfig.configFile().isPresent()) {
                String configFile = devServicesConfig.configFile().get();
                if (devServicesConfig.configClassPath()) {
                    container.withClasspathResourceMapping(configFile, "/config/mockserver.properties", BindMode.READ_ONLY);
                    log.infof(
                            "MockServer configuration class-path file '%s' mount to '/config/mockserver.properties' container file.",
                            configFile);
                } else {
                    if (Files.isRegularFile(Path.of(configFile))) {
                        container.withFileSystemBind(configFile, "/config/mockserver.properties", BindMode.READ_ONLY);
                        log.infof(
                                "MockServer configuration local file '%s' mount to '/config/mockserver.properties' container file.",
                                configFile);
                    } else {
                        log.warnf("MockServer configuration local file '%s' is regular file.", configFile);
                    }
                }
            }

            // mount directory with mocks
            if (devServicesConfig.configDir().isPresent()) {
                String configDir = devServicesConfig.configDir().get();
                Path path = Path.of(configDir);
                if (devServicesConfig.configClassPath()) {
                    container.withClasspathResourceMapping(configDir, "/" + path.getFileName(), BindMode.READ_ONLY);
                    log.infof("MockServer configuration class-path directory '%s' mount to '/%s' container directory.",
                            configDir,
                            path.getFileName());
                } else {
                    if (Files.isDirectory(path)) {
                        container.withFileSystemBind(configDir, "/" + path.getFileName(), BindMode.READ_ONLY);
                        log.infof("MockServer configuration local directory '%s' mount to '/%s' container directory.",
                                configDir,
                                path.getFileName());
                    } else {
                        log.warnf("MockServer configuration local directory '%s' is not directory.", configDir);
                    }
                }
            }

            // enable test-container reuse
            if (devServicesConfig.reuse()) {
                container.withReuse(true);
            }

            // whether to deactivate attempts to redirect when non-matching
            // default from configuration is false, because in tests, most users want a 404 when no request is matching
            // without this, they would then get a 502 bad gateway
            container.addEnv("MOCKSERVER_ATTEMPT_TO_PROXY_IF_NO_MATCHING_EXPECTATION",
                    Boolean.toString(devServicesConfig.attemptToProxyIfNoMatchingExpectation()));

            // start test-container
            super.start();

            log.infof("The mock-server server is ready to accept connections on %s", getConnectionInfo());
            log.infof("The mock-server dashboard %s", getDashboardUrl());
        }

        public String getDashboardUrl() {
            QuarkusPortMockServerContainer container = getContainer();
            return String.format("http://%s:%d/mockserver/dashboard", container.getHost(), container.getServerPort());
        }

        public Map<String, String> getConfig() {
            QuarkusPortMockServerContainer container = getContainer();
            return Map.of(
                    MockServerConfig.HOST, container.getDevHost(),
                    MockServerConfig.PORT, String.valueOf(container.getDevPort()),
                    MockServerConfig.ENDPOINT, container.getDevEndpoint(),
                    MockServerConfig.CLIENT_HOST, container.getHost(),
                    MockServerConfig.CLIENT_PORT, String.valueOf(container.getServerPort()),
                    MockServerConfig.DASHBOARD_URL, getDashboardUrl());
        }

        @Override
        public void close() {
            new ContainerShutdownCloseable(getContainer(), FEATURE_NAME).close();
        }
    }

    private static class QuarkusPortMockServerContainer extends MockServerContainer {
        private final OptionalInt fixedExposedPort;
        private final boolean useSharedNetwork;

        private final String hostName;

        public QuarkusPortMockServerContainer(DockerImageName dockerImageName, OptionalInt fixedExposedPort, String serviceName,
                String defaultNetworkId, boolean useSharedNetwork) {
            super(dockerImageName);
            this.fixedExposedPort = fixedExposedPort;
            this.useSharedNetwork = useSharedNetwork;

            if (serviceName != null) {
                withLabel(DEV_SERVICE_LABEL, serviceName);
            }

            this.hostName = ConfigureUtil.configureNetwork(this, defaultNetworkId, useSharedNetwork, FEATURE_NAME);
        }

        @Override
        protected void configure() {
            super.configure();

            if (useSharedNetwork) {
                return;
            }

            if (fixedExposedPort.isPresent()) {
                addFixedExposedPort(fixedExposedPort.getAsInt(), MOCKSERVER_EXPOSED_PORT);
            } else {
                addExposedPort(MOCKSERVER_EXPOSED_PORT);
            }
        }

        public String getDevEndpoint() {
            if (useSharedNetwork) {
                return String.format("http://%s:%d", hostName, MOCKSERVER_EXPOSED_PORT);
            }
            return super.getEndpoint();
        }

        public int getDevPort() {
            if (useSharedNetwork) {
                return MOCKSERVER_EXPOSED_PORT;
            }

            if (fixedExposedPort.isPresent()) {
                return fixedExposedPort.getAsInt();
            }
            return super.getServerPort();
        }

        public String getDevHost() {
            return useSharedNetwork ? hostName : super.getHost();
        }
    }

    private static String loadDefaultVersion() {
        Properties properties = new Properties();
        try (InputStream in = DevServicesMockServerProcessor.class.getResourceAsStream(VERSION_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + VERSION_RESOURCE);
            }
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + VERSION_RESOURCE, e);
        }
        String version = properties.getProperty(VERSION_KEY);
        if (version == null || version.isBlank() || version.contains("${")) {
            throw new IllegalStateException("Invalid " + VERSION_KEY + " in " + VERSION_RESOURCE + ": " + version);
        }
        return version.trim();
    }
}
