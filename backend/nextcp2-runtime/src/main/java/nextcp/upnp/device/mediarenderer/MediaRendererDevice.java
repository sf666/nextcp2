package nextcp.upnp.device.mediarenderer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.StringUtils;
import org.jupnp.model.meta.RemoteDevice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import nextcp.config.RendererConfig;
import nextcp.domainmodel.device.services.IInfoService;
import nextcp.domainmodel.device.services.IPlaylistService;
import nextcp.domainmodel.device.services.IProductService;
import nextcp.domainmodel.device.services.IRadioService;
import nextcp.domainmodel.device.services.ITransport;
import nextcp.dto.DeviceDriverState;
import nextcp.dto.ContainerItemDto;
import nextcp.dto.ItemDto;
import nextcp.dto.MediaRendererDto;
import nextcp.dto.MediaRendererServicesDto;
import nextcp.dto.PlayRequestDto;
import nextcp.dto.RendererDeviceConfiguration;
import nextcp.dto.ToastrMessage;
import nextcp.dto.TrackInfoDto;
import nextcp.dto.TrackTimeDto;
import nextcp.dto.TransportServiceStateDto;
import nextcp.service.ISchedulerService;
import nextcp.service.SchedulerService;
import nextcp.upnp.GenActionException;
import nextcp.upnp.device.BaseDevice;
import nextcp.upnp.device.mediarenderer.avtransport.AvTransportEventListener;
import nextcp.upnp.device.mediarenderer.avtransport.AvTransportEventPublisher;
import nextcp.upnp.device.mediarenderer.avtransport.Upnp_AVTransportBridge;
import nextcp.upnp.device.mediarenderer.ohinfo.OhInfoServiceEventListener;
import nextcp.upnp.device.mediarenderer.ohinfo.Oh_InfoServiceImpl;
import nextcp.upnp.device.mediarenderer.ohradio.OhRadioBridge;
import nextcp.upnp.device.mediarenderer.ohradio.OhRadioServiceEventListener;
import nextcp.upnp.device.mediarenderer.ohtime.OhTimeServiceEventListener;
import nextcp.upnp.device.mediarenderer.ohtransport.OhTransportBridge;
import nextcp.upnp.device.mediarenderer.ohtransport.OhTransportEventListener;
import nextcp.upnp.device.mediarenderer.playlist.CpPlaylistService;
import nextcp.upnp.device.mediarenderer.playlist.OhPlaylistBridge;
import nextcp.upnp.device.mediarenderer.playlist.OhPlaylistServiceEventListener;
import nextcp.upnp.device.mediarenderer.product.OhProductServiceBridge;
import nextcp.upnp.device.mediarenderer.product.OhProductServiceEventListener;
import nextcp.upnp.device.mediarenderer.renderingControl.RenderingControlEventListener;
import nextcp.upnp.device.mediarenderer.volume.OhVolumeServiceEventListener;
import nextcp.upnp.modelGen.avopenhomeorg.credentials1.CredentialsService;
import nextcp.upnp.modelGen.avopenhomeorg.info1.InfoService;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.PlaylistService;
import nextcp.upnp.modelGen.avopenhomeorg.playlist1.actions.InsertInput;
import nextcp.upnp.modelGen.avopenhomeorg.product1.ProductService;
import nextcp.upnp.modelGen.avopenhomeorg.radio1.RadioService;
import nextcp.upnp.modelGen.avopenhomeorg.time1.TimeService;
import nextcp.upnp.modelGen.avopenhomeorg.transport1.TransportService;
import nextcp.upnp.modelGen.avopenhomeorg.transport1.actions.ModeInfoOutput;
import nextcp.upnp.modelGen.avopenhomeorg.transport1.actions.ModesOutput;
import nextcp.upnp.modelGen.avopenhomeorg.volume1.VolumeService;
import nextcp.upnp.modelGen.schemasupnporg.aVTransport1.AVTransportService;
import nextcp.upnp.modelGen.schemasupnporg.connectionManager1.ConnectionManagerService;
import nextcp.upnp.modelGen.schemasupnporg.renderingControl2.RenderingControlService;
import nextcp.util.BackendException;
import nextcp.util.FailureReason;

/**
 * This class represents s device and it's capabilities.
 */
public class MediaRendererDevice extends BaseDevice implements ISchedulerService
{
    private static final Logger log = LoggerFactory.getLogger(MediaRendererDevice.class.getName());

    private boolean deviceIsEnabledByUser;
    private boolean serviceOffline = false;

    /** Ticks between two attempts to reach a device that was marked offline (one per minute). */
    private static final long OFFLINE_RETRY_TICKS = 60;
    private static final long TIME_EVENT_MAX_AGE_MS = 5000;
    private long lastTimeSubscriptionRetry = System.nanoTime();
    private long lastInfoSubscriptionRetry = System.nanoTime();
    private CompletableFuture<String> sinkProtocolInfo;
    private long sinkProtocolInfoRequestedAt;
    
    @Autowired
    private MediaRendererFactories factories = null;

    @Autowired
    private RendererConfig rendererConfigService = null;

    private RendererDeviceConfiguration rendererConfig = null;

    @Autowired
    private SchedulerService schedulerService = null;

    @Autowired
    private ApplicationEventPublisher eventPublisher = null;

    // Logical driver = (Open home or Upnp)
    private IDeviceDriver deviceDriver = null;
    
    // Physical driver is for controlling AV receiver
    private IDeviceDriver physicalDriver = null;

    private List<MediaRendererServicesDto> services = new ArrayList<>();

    
    // private IDeviceDriverService
    private ServiceInitializer serviceInitializer = new ServiceInitializer();

    // Event Listener for services. Service state variable is held here.
    protected AvTransportEventListener avTransportEventListener = null;
    protected AvTransportEventPublisher avTransportEventPublisher = null;
    protected RenderingControlEventListener renderingControlEventListener = null;
    protected OhInfoServiceEventListener ohInfoServiceEventListener = null;
    protected OhTimeServiceEventListener ohTimeServiceEventListener = null;
    protected OhRadioServiceEventListener ohRadioServiceEventListener = null;
    protected OhProductServiceEventListener ohProductServiceEventListener = null;
    protected OhVolumeServiceEventListener ohVolumeServiceEventListener = null;
    protected OhTransportEventListener ohTransportEventListener = null;
    protected OhPlaylistServiceEventListener ohPlaylistServiceEventListener = null;

    // upnp
    protected AVTransportService upnp_avTransportService = null;
    protected RenderingControlService upnp_renderingControlService = null;
    protected ConnectionManagerService upnp_connectionManagerService = null;
    protected UpnpDeviceDriver upnpDeviceDriver = null;

    // upnp wrapper for transport information. OpenHome has an own implementation.
    protected Upnp_AVTransportBridge avTransportBridge = null;
    // In case no OpenHome playlist service is available, we use an internal playlist implementation.
    protected CpPlaylistService playlist = null;
    
    // openhome services
    protected InfoService oh_infoService = null;
    protected TimeService oh_timeService = null;
    protected VolumeService oh_volumeService = null;
    protected CredentialsService oh_credentialsService = null;
    protected PlaylistService oh_playlistService = null;
    protected RadioService oh_radioService = null;
    protected ProductService oh_productService = null;
    protected TransportService oh_transportService = null;
    protected OpenHomeDeviceDriver ohDeviceDriver = null;

    // Bridges to openhome services above
    protected OhRadioBridge oh_radioBridge = null;
    protected OhPlaylistBridge oh_playlistBridge = null;

    // Delegate services to generated models
    protected ITransport transportBridge = null;
    protected IPlaylistService playlistService = null;
    protected IRadioService radioService = null;
    protected IProductService productService = null;
    protected IInfoService infoService = null;

    // Remembered per device: this renderer's OpenHome Radio source rejected playing an arbitrary
    // stream URL (e.g. Linn returns 708 for SetChannel). Once set, we skip the Radio attempt and go
    // straight to AVTransport. Reset on re-discovery (new device instance), so we try once again.
    private volatile boolean radioPlayUnsupported = false;

    public MediaRendererDevice(RemoteDevice device, boolean enabledByUser)
    {
        super(device);
        this.deviceIsEnabledByUser = enabledByUser;
    }

    @PostConstruct
    public void initServices()
    {
    	if (!deviceIsEnabledByUser) {
    		log.debug("{} is disabled by user. No services will be created ... ", getFriendlyName());
    		return;
    	}
    	
    	setServicesOffline(false);
        initDeviceServices();

        if (hasUpnpAvTransport())
        {
        	log.info(String.format("[%s] init AVTransportService.", getFriendlyName()));
            avTransportBridge = new Upnp_AVTransportBridge(upnp_avTransportService, this);
            avTransportEventListener = new AvTransportEventListener(this);
            upnp_avTransportService.addSubscriptionEventListener(avTransportEventListener);
            avTransportEventPublisher = new AvTransportEventPublisher(this);
            avTransportEventListener.addEventListener(avTransportEventPublisher);
            avTransportEventListener.addEventListener(avTransportBridge);
        }
        else
        {
        	log.info(String.format("[%s] Device doesn't support AVTransportService.", getFriendlyName()));
        }

        if (hasOhInfoService())
        {
        	log.info(String.format("[%s] initialize OpenHome info service ...", getFriendlyName()));
            // ServiceInitializer attaches the listener before SUBSCRIBE can deliver an event.
            this.infoService = new Oh_InfoServiceImpl(oh_infoService, ohInfoServiceEventListener);
        }
        else
        {
            // Extract Info's from AVTransport ...
        	log.info(String.format("[%s] polling AVTransport track information ...", getFriendlyName()));
            this.infoService = avTransportBridge;
            schedulerService.addNotifierOneSecond(this);
        }

        if (hasOhVolumeService())
        {
        	log.info(String.format("[%s] initialize OpenHome volume service ...", getFriendlyName()));
            ohVolumeServiceEventListener = new OhVolumeServiceEventListener(this);
            oh_volumeService.addSubscriptionEventListener(ohVolumeServiceEventListener);
        }

        if (hasUpnpRenderingControlService())
        {
        	log.info(String.format("[%s] initialize OpenHome rendering control service ...", getFriendlyName()));
            renderingControlEventListener = new RenderingControlEventListener(this);
            upnp_renderingControlService.addSubscriptionEventListener(renderingControlEventListener);
        }

        if (hasOhTimeService())
        {
        	log.info(String.format("[%s] initialize OpenHome time service ...", getFriendlyName()));
            // ServiceInitializer attaches the listener before the first subscription event arrives.
        }
        else
        {
        	log.info(String.format("[%s] polling AVTransport time information ...", getFriendlyName()));
            schedulerService.addNotifierOneSecond(this);
        }

        if (hasOhPlaylistService())
        {
            playlist = null;
        	log.info(String.format("[%s] PlaylistSerive: initialize OpenHome playlist implementation ...", getFriendlyName()));
            oh_playlistBridge = new OhPlaylistBridge(oh_playlistService, getDtoBuilder(), this);
            OhPlaylistBridge ohPlaylist = oh_playlistBridge;
            ohPlaylistServiceEventListener = new OhPlaylistServiceEventListener(ohPlaylist, this);
            oh_playlistService.addSubscriptionEventListener(ohPlaylistServiceEventListener);
            playlistService = ohPlaylist;
        }
        else
        {
            // no OH servies. Playlist will be internally controlled by this control point.
        	log.info(String.format("[%s] PlaylistSerive: initialize nextCp/2 playlist implementation ...", getFriendlyName()));
            if (avTransportEventListener != null && hasUpnpAvTransport())
            {
                if (playlist == null)
                {
                    playlist = new CpPlaylistService(this);
                }
                playlistService = playlist;
                avTransportEventListener.addEventListener(playlist);
            }
        }

        if (hasProductService())
        {
        	log.info(String.format("[%s] initialize OpenHome product service ...", getFriendlyName()));
            ohProductServiceEventListener = new OhProductServiceEventListener(getEventPublisher(), this);
            oh_productService.addSubscriptionEventListener(ohProductServiceEventListener);
            productService = new OhProductServiceBridge(oh_productService, ohProductServiceEventListener, getDtoBuilder());
        }

        if (hasRadioService())
        {
        	log.info(String.format("[%s] initialize OpenHome radio service ...", getFriendlyName()));
            oh_radioBridge = new OhRadioBridge(oh_radioService, getDtoBuilder(), this);
            radioService = oh_radioBridge;
            ohRadioServiceEventListener = new OhRadioServiceEventListener(this);
            oh_radioService.addSubscriptionEventListener(ohRadioServiceEventListener);
        }

        //
        // 2nd step: Identify available services and glue correct bridges together
        //

        // transport bridge (transport state publishing) ...
        if (hasOhTransport())
        {
        	log.info(String.format("[%s] initialize OpenHome transport service ...", getFriendlyName()));
            ohTransportEventListener = new OhTransportEventListener(this);
            oh_transportService.addSubscriptionEventListener(ohTransportEventListener);
            ohTransportEventListener.setShouldPublishTransportServiceState(true);
            transportBridge = new OhTransportBridge(this, oh_transportService, ohTransportEventListener, eventPublisher);

            // In case we have both (oh & upnp) transport services, disable sending AVTransport
            if (avTransportEventPublisher != null) {
                avTransportEventPublisher.setShouldPublishTransportServiceState(false);
            }
        }
        else if (avTransportEventPublisher != null)
        {
        	log.info(String.format("[%s] using AVTransport information for transport services ...", getFriendlyName()));
            transportBridge = avTransportBridge;
            avTransportEventPublisher.setShouldPublishTransportServiceState(true);
        } else {
        	log.warn("device has no transport service {} ", getFriendlyName());
        }

        // must be called after OH Services!
        updateDeviceDriver();
        // OpenHome devices also need a watchdog when a GENA subscription stops delivering.
        schedulerService.addNotifierOneSecond(this);
    }

    @PreDestroy
    public void stopStateUpdates()
    {
        if (schedulerService != null) schedulerService.removeNotifierOneSecond(this);
    }

    
    public void updateDeviceDriver()
    {
        deviceDriver = createDeviceDriver();
    }

    public void deviceUpdated() {
    	initServices();
    }
    
    
    public void renewServices() {
    	try {
        	log.trace("{}: renewing services ...", getFriendlyName());
        	serviceInitializer.renewServices(getUpnpService(), getDevice(), this, services);
    	} catch (Exception e) {
    		log.warn("renew service failed. Setting ");
    		setServicesOffline(true);
    	}
    }
    
    private void initDeviceServices()
    {
        updateRendererConfig();
        services.clear();
        serviceInitializer.initializeServices(getUpnpService(), getDevice(), this, services);
        rendererConfig.mediaRenderer = getAsDto();
        rendererConfigService.updateRendererDevice(rendererConfig);
    }

    private void updateRendererConfig()
    {
        rendererConfig = rendererConfigService.getMediaRendererConfig(getUDN().getIdentifierString());
        if (rendererConfig == null)
        {
            rendererConfig = rendererConfigService.addMediaRendererDeviceConfig(this);
        }
    }

    public List<MediaRendererServicesDto> getServices()
    {
        return services;
    }

    private boolean hasOhVolumeService()
    {
        return oh_volumeService != null;
    }

    /**
     * <pre>
     * The streamer connected to the physical device driver (amplifier / receiver) is OpenHome compatible. 
     * 
     * Attention: Openhome product & volume service must be initialized first!
     * </pre>
     * 
     * @return
     */
    private IDeviceDriver getOhDeviceDriver(IDeviceDriver physicalDeviceDriver)
    {
        if (productService == null)
        {
            log.debug("Product service is not initialized ... OH device driver is not being created for device " + getFriendlyName());
            return null;
        }
        if (oh_volumeService == null)
        {
            log.debug("Volume service is not initialized ... OH device driver is not being created." + getFriendlyName());
            return null;
        }

        if (ohDeviceDriver == null)
        {
            ohDeviceDriver = new OpenHomeDeviceDriver(this, getEventPublisher(), productService, oh_volumeService, physicalDeviceDriver,
                    rendererConfig.setCoveredUpnpDeviceToMaxVolume);
            log.info("Added OpenHome Implementation for volume and power control to device " + getFriendlyName());
            if (ohProductServiceEventListener != null)
            {
                ohProductServiceEventListener.addStandbyCallback(ohDeviceDriver);
            }
            else
            {
                log.debug("no ohProductServiceEventListener available. No standby updates will be available for device " + getFriendlyName());
            }
            if (ohVolumeServiceEventListener != null)
            {
                ohVolumeServiceEventListener.addDeviceDriverCallback(ohDeviceDriver);
            }
            else
            {
                log.debug("no ohVolumeServiceEventListener available. No volume updates will be available.");
            }
        }
        return ohDeviceDriver;
    }

    /**
     * The streamer which is connected to an amplifier / receiver has an UPnP AV implementation.
     * 
     * The amplifier is controlled by the physical device driver. The streamer by the class UpnpDeviceDriver.
     * 
     * @param physicalDeviceDriver
     * @return
     */
    private IDeviceDriver getUpnpDeviceDriver(IDeviceDriver physicalDeviceDriver)
    {
        if (upnp_renderingControlService == null)
        {
            log.debug("Rendering Control Service is not initialized ... UPnP device driver is not being created.");
            return null;
        }

        if (upnpDeviceDriver == null)
        {
            upnpDeviceDriver = new UpnpDeviceDriver(this, getEventPublisher(), upnp_renderingControlService, physicalDeviceDriver, rendererConfig.setCoveredUpnpDeviceToMaxVolume);
            log.info("Using UPnP Implementation for volume control for device " + getFriendlyName());

            if (renderingControlEventListener != null)
            {
                renderingControlEventListener.addDeviceDriverCallback(upnpDeviceDriver);
            }
            else
            {
                log.debug("no renderingControlEventListener available. No volume updates will be available.");
            }
        }
        return upnpDeviceDriver;
    }

    public boolean hasRadioService()
    {
        return oh_radioService != null;
    }

    public boolean hasOhPlaylistService()
    {
        // return false;
        return oh_playlistService != null;
    }

    public boolean hasOhTimeService()
    {
        return oh_timeService != null;
    }

    public boolean hasOhInfoService()
    {
        return oh_infoService != null;
    }

    public boolean hasOhRadioService()
    {
        return oh_radioService != null;
    }

    protected IDeviceDriver getDeviceDriver()
    {
        return deviceDriver;
    }

    /**
     * Create or recreate device driver. Can be called, after configuration has changed.
     */
    private IDeviceDriver createDeviceDriver()
    {
        updateRendererConfig();
        IDeviceDriver dd = null;

        if (rendererConfig != null && !StringUtils.isBlank(rendererConfig.deviceDriverType))
        {
            physicalDriver = factories.createDeviceDriver(getUdnAsString(), rendererConfig.deviceDriverType, rendererConfig.connectionString);
            log.info(String.format("External AV Device Driver created of type '%s' for device '%s'. Connection string : %s", rendererConfig.deviceDriverType, getFriendlyName(),
                    rendererConfig.connectionString));
        }
        dd = getOhDeviceDriver(physicalDriver);
        if (dd == null)
        {
            dd = getUpnpDeviceDriver(physicalDriver);
        }
        if (dd == null)
        {
            log.info("Attention: No device driver configured for device : " + getFriendlyName());
        }
        return dd;
    }

    public AvTransportEventPublisher getAvTransportEventPublisher()
    {
        if (avTransportEventPublisher == null)
        {
            throw new BackendException(BackendException.SERVICE_UNAVAILABLE_AVTRANSPORT, "AV Transport Service unavailable");
        }
        return avTransportEventPublisher;
    }

    public AvTransportEventListener getAvTransportEventListener()
    {
        if (avTransportEventListener == null)
        {
            throw new BackendException(BackendException.SERVICE_UNAVAILABLE_AVTRANSPORT, "AV Transport Service unavailable");
        }
        return avTransportEventListener;
    }

    public boolean hasDeviceDriver()
    {
        return deviceDriver != null;
    }

    public boolean hasUpnpAvTransport()
    {
        return upnp_avTransportService != null;
    }

    /**
     * The AVTransport service as it stands now. {@link #checkServicesOnline()} replaces the service
     * objects when the device was marked offline, so a caller that kept the one it was handed at
     * construction time would keep talking to a service that is no longer registered.
     */
    public AVTransportService getUpnpAvTransportService()
    {
        return upnp_avTransportService;
    }

    public boolean hasOhTransport()
    {
        return oh_transportService != null;
    }

    public boolean hasUpnpRenderingControlService()
    {
        return upnp_renderingControlService != null;
    }

    public boolean hasProductService()
    {
        return oh_productService != null;
    }

    public MediaRendererDto getAsDto()
    {
        if (productService != null)
        {
            return new MediaRendererDto(getBiggestIconUrl(), getUDN().getIdentifierString(), getFriendlyName(), services, productService.getCurrentInputSource(), productService.getSourceList());
        }
        return new MediaRendererDto(getBiggestIconUrl(), getUDN().getIdentifierString(), getFriendlyName(), services, null, null);
    }

    //
    // Action delegates
    // ===========================================================

    public IPlaylistService getPlaylistServiceBridge()
    {
        return playlistService;
    }

    public ITransport getTransportServiceBridge()
    {
        return transportBridge;
    }

    /**
     * Raw OpenHome Transport service (or {@code null} if the device has none). Exposed so callers can
     * use {@code Transport.PlayAs} directly — the {@link ITransport} bridge doesn't surface it.
     */
    public TransportService getOhTransportService()
    {
        return oh_transportService;
    }

    /**
     * Diagnostic helper (temporary): logs the PlayAs Modes advertised by the OpenHome Transport
     * service, if the device has one. This tells us whether a future migration from the legacy
     * Radio service to Transport.PlayAs is viable on this renderer and which Mode string it would
     * accept. Logged at WARN so it survives the default log level and nothing is lost.
     */
    public void logTransportModesForDiagnostics()
    {
        if (!hasOhTransport())
        {
            log.warn("[{}] Transport diagnostics: device has NO OpenHome Transport service (only legacy Radio/AVTransport available).", getFriendlyName());
            return;
        }
        try
        {
            ModesOutput modes = oh_transportService.modes();
            log.warn("[{}] Transport diagnostics: advertised PlayAs Modes = '{}'", getFriendlyName(), modes != null ? modes.Modes : "<null>");
        }
        catch (Exception e)
        {
            log.warn("[{}] Transport diagnostics: querying Transport.Modes failed: {}", getFriendlyName(), e.getMessage(), e);
        }
        try
        {
            ModeInfoOutput mi = oh_transportService.modeInfo();
            log.warn("[{}] Transport diagnostics: current mode capabilities canSkipNext={} canSkipPrevious={} canRepeat={} canShuffle={}",
                getFriendlyName(), mi.CanSkipNext, mi.CanSkipPrevious, mi.CanRepeat, mi.CanShuffle);
        }
        catch (Exception e)
        {
            log.warn("[{}] Transport diagnostics: querying Transport.ModeInfo failed: {}", getFriendlyName(), e.getMessage(), e);
        }
    }

    public Upnp_AVTransportBridge getAvTransportBridge()
    {
        return avTransportBridge;
    }

    public IRadioService getRadioServiceBridge()
    {
        return radioService;
    }

    public boolean isRadioPlayUnsupported()
    {
        return radioPlayUnsupported;
    }

    public void setRadioPlayUnsupported(boolean radioPlayUnsupported)
    {
        this.radioPlayUnsupported = radioPlayUnsupported;
    }

    public IProductService getProductService()
    {
        return productService;
    }

    public TrackInfoDto getTrackInfo()
    {
        TrackInfoDto ti = infoService.getTrackinfo();
        ti.mediaRendererUdn = getUDN().getIdentifierString();
        if (org.apache.commons.lang3.StringUtils.isAllBlank(ti.currentTrack.albumArtUrl)) {
        	ti.currentTrack.albumArtUrl = "/assets/images/folder-bg.png";
        }
        return ti;
    }

    /**
     * 
     */
    @Override
    public void tick(long counter)
    {
    	if (!deviceIsEnabledByUser) {
    		log.trace("{}: skipping tick, because device is not enabled.", getFriendlyName());
    		return;
    	}
        if (this.serviceOffline)
        {
            // Not every tick: a device that is really gone should not be hammered, but one that
            // answers again has to be picked up without waiting for the user to press play.
            if (counter % OFFLINE_RETRY_TICKS == 0)
            {
                checkServicesOnline();
            }
            lastTickPlaying = false;
            return;
        }
        if (hasOhInfoService() && tickWaitPeriodPassed(counter) && !ohInfoServiceEventListener.isReceivingEvents())
        {
            updateOpenHomeInfo();
        }
        if (playlist != null && tickWaitPeriodPassed(counter))
        {
            playlist.refreshPlayback();
        }
        if (hasOhTimeService())
        {
            if (tickWaitPeriodPassed(counter) && !ohTimeServiceEventListener.hasRecentEvents(TIME_EVENT_MAX_AGE_MS))
            {
                updateOpenHomeTime();
            }
            lastTickPlaying = false;
            return;
        }
        try
        {
            // Poll immediately when playback has just started instead of waiting for the next 5s
            // slot, so the UI, which counts the seconds up between two samples, starts from a fresh
            // position. transportIsPlaying() only reads the state cached from GENA events, so
            // evaluating it on every tick costs no UPnP traffic.
            boolean playing = transportIsPlaying();
            boolean startedPlaying = playing && !lastTickPlaying;
            lastTickPlaying = playing;

            if (avTransportBridge != null && (tickWaitPeriodPassed(counter) || startedPlaying) && playing)
            {
            	// no OpenHome -> need to poll time and transport state information from AVTransport
            	
                log.trace(String.format("%s: polling AVTransport state ...", getFriendlyName()));
                TrackTimeDto dto = avTransportBridge.generateTractTimeDto();
                eventPublisher.publishEvent(dto);

                TransportServiceStateDto transportState = transportBridge.getCurrentTransportServiceState();
                eventPublisher.publishEvent(transportState);
            }
        }
        catch (GenActionException e) {
            log.debug("Action call failed.", e);
            setServicesOffline(true);
        }
        catch (Exception e)
        {
            log.debug("tick failed", e);
        }
    }

    private boolean tickWaitPeriodPassed(long counter) {
    	return counter % 5 == 0;
    }

    private void updateOpenHomeTime()
    {
        try
        {
            TransportServiceStateDto state = transportBridge.getCurrentTransportServiceState();
            eventPublisher.publishEvent(state);
            if (!isPlayingState(state.transportState))
            {
                return;
            }
            if (oh_timeService.hasAction("Time"))
            {
                try
                {
                    eventPublisher.publishEvent(ohTimeServiceEventListener.fromSnapshot(oh_timeService.time()));
                }
                catch (Exception e)
                {
                    log.debug("Time snapshot failed for {}", getFriendlyName(), e);
                }
            }
            else if (avTransportBridge != null)
            {
                eventPublisher.publishEvent(avTransportBridge.generateTractTimeDto());
            }
            long now = System.nanoTime();
            if (now - lastTimeSubscriptionRetry >= TimeUnit.SECONDS.toNanos(30))
            {
                lastTimeSubscriptionRetry = now;
                log.info("Time events missing for {}, subscribing again", getFriendlyName());
                try
                {
                    oh_timeService.unsubscribeService(getUpnpService(), getDevice());
                }
                catch (Exception e)
                {
                    log.debug("Could not remove previous Time subscription for {}", getFriendlyName(), e);
                }
                ohTimeServiceEventListener = new OhTimeServiceEventListener(getEventPublisher(), this);
                oh_timeService = new TimeService(getUpnpService(), getDevice(), ohTimeServiceEventListener);
            }
        }
        catch (Exception e)
        {
            log.debug("Could not recover Time updates for {}", getFriendlyName(), e);
        }
    }

    private void updateOpenHomeInfo()
    {
        try
        {
            // Keep now playing current while a failed subscription is being recovered. Reading a
            // snapshot must not mark the subscription healthy; only actual GENA delivery does.
            eventPublisher.publishEvent(getTrackInfo());
        }
        catch (Exception e)
        {
            log.debug("Could not read Info snapshot for {}", getFriendlyName(), e);
        }
        try
        {
            long now = System.nanoTime();
            if (now - lastInfoSubscriptionRetry >= TimeUnit.SECONDS.toNanos(30))
            {
                lastInfoSubscriptionRetry = now;
                log.info("Info events missing for {}, subscribing again", getFriendlyName());
                try
                {
                    oh_infoService.unsubscribeService(getUpnpService(), getDevice());
                }
                catch (Exception e)
                {
                    log.debug("Could not remove previous Info subscription for {}", getFriendlyName(), e);
                }
                ohInfoServiceEventListener = new OhInfoServiceEventListener(this);
                oh_infoService = new InfoService(getUpnpService(), getDevice(), ohInfoServiceEventListener);
                infoService = new Oh_InfoServiceImpl(oh_infoService, ohInfoServiceEventListener);
            }
        }
        catch (Exception e)
        {
            log.debug("Could not recover Info updates for {}", getFriendlyName(), e);
        }
    }

    static boolean isPlayingState(String state)
    {
        return "PLAYING".equalsIgnoreCase(state) || "TRANSITIONING".equalsIgnoreCase(state);
    }

    /** Whether playback was running on the previous tick; used to detect the start of playback. */
    private boolean lastTickPlaying = false;
    
    
    private boolean transportIsPlaying()
    {
        try
        {
            if (transportBridge == null)
            {
                return false;
            }
            TransportServiceStateDto state = transportBridge.getCurrentTransportServiceState();
            log.trace("{}: Transport State is : {}", getFriendlyName(), state != null ? state.transportState : "NULL");
            return state != null && isPlayingState(state.transportState);
        }
        catch (Exception e)
        {
            log.warn("transportIsPlaying failed", e);
            return false;
        }
    }

    // Device operations

    public void setVolume(int vol)
    {
        try
        {
            log.debug("setting volume to {}", vol);
            if (getDeviceDriver() == null)
            {
                eventPublisher.publishEvent(new ToastrMessage(null, "error", "Volume", "no device driver available"));
                return;
            }
            getDeviceDriver().setVolume(vol);
        }
        catch (Exception e)
        {
            log.warn("setVolume failed", e);
        }
    }

    public void setDeviceDriverInput(String input)
    {
        try
        {
            log.debug("setting input to {}", input);
            if (getDeviceDriver() == null)
            {
                eventPublisher.publishEvent(new ToastrMessage(null, "error", "Volume", "no device driver available"));
                return;
            }
            getDeviceDriver().setInput(input);
        }
        catch (Exception e)
        {
            log.warn("setInput failed", e);
        }
    }

    public DeviceDriverState getDeviceDriverState()
    {
        try
        {
            return getDeviceDriver().getDeviceDriverState();
        }
        catch (Exception e)
        {
            log.warn("getDeviceDriverState failed", e);
            return null;
        }
    }

    public void setStandby(boolean standbyState)
    {
        try
        {
            getDeviceDriver().setStandby(standbyState);
        }
        catch (Exception e)
        {
            log.warn("setStandby failed", e);
        }
    }

    /**
     * Attention: UPnP device driver has not Standby information!
     * 
     * @return
     */
    public boolean getStandby()
    {
        try
        {
            return getDeviceDriver().getStandby();
        }
        catch (Exception e)
        {
            log.warn("getStandby failed", e);
            return true;
        }
    }

    @Override
    public String toString()
    {
        return "MediaRenderer : " + getFriendlyName();
    }
    
    /**
     * If a device doesn't respond to UPnP actions, it will be set offline.
     *  
     * @param state
     */
    public void setServicesOffline(boolean state) {
    	log.warn("{} : setting services offline to : {}", getFriendlyName(), state);
    	this.serviceOffline = state;
    }
    
    // called when device was removed from registry
    public void removed() {
    	setServicesOffline(true);
    	// A device can be removed before it ever got a driver - it went away while it was still
    	// being set up, which is what a media server restart looks like from here. Throwing at
    	// this point killed the jupnp listener thread and left the device half removed: still
    	// listed in the registry, but no action reaching it any more.
    	if (physicalDriver != null) {
    		physicalDriver.stop();
    	}
    }
    
	/**
	 * Rebuilds the services of a device that was marked offline, and takes the mark off again when
	 * that worked. Without clearing it the device stayed offline for good: the tick below stops
	 * polling an offline device, so nothing ever tried the device again, and every command rebuilt
	 * the services anew.
	 */
	public void checkServicesOnline() {
		if (!serviceOffline) {
			return;
		}
		try {
			// Recreate bridges as well as subscriptions so listeners and action calls use the new services.
			initServices();
			setServicesOffline(false);
		} catch (Exception e) {
			setServicesOffline(true);
			log.debug("{}: services are still not reachable", getFriendlyName(), e);
		}
	}

	public void setTrimBalance(Integer balance) {
        try
        {
            log.debug("setting balance to {}", balance);
            if (getDeviceDriver() == null)
            {
                eventPublisher.publishEvent(new ToastrMessage(null, "error", "Balance", "no device driver available"));
                return;
            }
            getDeviceDriver().setTrimBalance(balance);
        }
        catch (Exception e)
        {
            log.warn("setVolume failed", e);
        }
	}
	
	public boolean isPlaylistPlaying() {
		log.debug("isPlaylistPlaying called ... ");
		if (getProductService() != null) {		
			log.debug("Device has product service. Checking current input source ... ");
			var source = getProductService().getCurrentInputSource();
			if (source != null && "Playlist".equalsIgnoreCase(source.Type)) {
				log.debug("OhService : current input source is playlist ... ");
				return true;
			} else {
				log.debug("OhService : current input source is not playlist ... ");
				return false;
			}
		} else if (playlist != null) {
			if (playlist.isPlaylistPlaying()) {
				log.debug("CpPlaylistService : playlist is playing ... ");
				return true;
			} else {
				log.debug("CpPlaylistService : playlist is not playing ... ");
				return false;
			}
		}
		log.debug("no playlist service available ... ");
		return false;
	}
	
	/** Accessors for internal services
	 * 
	 * @return ControlPoint internal playlist implementation
	 */
	public CpPlaylistService getPlaylist() {
		return playlist;
	}

    public void preparePlayback(PlayRequestDto request) {
        getDtoBuilder().selectUmsPlayback(request.streamUrl, request.streamMetadata, this::readSinkProtocolInfo)
            .ifPresent(resource -> {
                request.streamUrl = resource.url();
                request.streamMetadata = resource.metadata();
            });
    }

    public void preparePlayback(ContainerItemDto container) {
        if (container.items != null) {
            for (ItemDto item : container.items) {
                getDtoBuilder().selectUmsPlayback(item.streamingURL, item.currentTrackMetadata, this::readSinkProtocolInfo)
                    .ifPresent(resource -> {
                        if (!resource.url().equals(item.streamingURL) && resource.audioFormat() != null) {
                            if (item.audioFormat != null && Boolean.TRUE.equals(item.audioFormat.isStreaming)) {
                                resource.audioFormat().isStreaming = true;
                            }
                            item.audioFormat = resource.audioFormat();
                        }
                        item.streamingURL = resource.url();
                        item.currentTrackMetadata = resource.metadata();
                    });
            }
        }
    }

    /** Plays a library track and reports whether it reused an entry in the OpenHome queue. */
    public boolean playTrack(PlayRequestDto request) {
        preparePlayback(request);
        CpPlaylistService internalQueue = getPlaylist();
        if (internalQueue != null) {
            internalQueue.playResource(request.streamUrl, request.streamMetadata);
            return false;
        }

        IPlaylistService queue = getPlaylistServiceBridge();
        if (queue != null && isPlaylistPlaying() && queue.seekId(request.streamUrl)) {
            queue.play();
            return true;
        }
        Upnp_AVTransportBridge bridge = getAvTransportBridge();
        if (bridge != null) {
            bridge.play(request.streamUrl, request.streamMetadata);
        } else if (queue != null) {
            InsertInput track = new InsertInput();
            track.Uri = request.streamUrl;
            track.Metadata = request.streamMetadata;
            queue.seekId(queue.insertLast(track));
            queue.play();
        } else {
            throw new IllegalStateException("The selected renderer has no music playback service.");
        }
        return false;
    }

    public void playContainer(ContainerItemDto items, Boolean shuffle) {
        IPlaylistService queue = getPlaylistServiceBridge();
        if (queue == null) {
            throw new IllegalStateException("The selected renderer has no playlist service.");
        }

        preparePlayback(items);
        queue.insertAndPlayContainer(items, shuffle);
    }

    private String readSinkProtocolInfo() {
        return requestSinkProtocolInfo().join();
    }

    private synchronized CompletableFuture<String> requestSinkProtocolInfo() {
        long now = System.nanoTime();
        if (sinkProtocolInfo == null || now - sinkProtocolInfoRequestedAt >= TimeUnit.MINUTES.toNanos(1)) {
            sinkProtocolInfoRequestedAt = now;
            var service = upnp_connectionManagerService;
            sinkProtocolInfo = service != null && service.hasAction("GetProtocolInfo")
                ? CompletableFuture.supplyAsync(() -> service.getProtocolInfo().Sink, Thread::startVirtualThread)
                    .completeOnTimeout("", 2, TimeUnit.SECONDS).exceptionally(failure -> {
                        log.debug("Cannot read {} sink protocolInfo", getFriendlyName(), failure);
                        return "";
                    })
                : CompletableFuture.completedFuture("");
        }
        return sinkProtocolInfo;
    }

    public boolean playStream(PlayRequestDto playRequest) {
        preparePlayback(playRequest);
        if (hasRadioService() && !isRadioPlayUnsupported())
        {
            try
            {
                if (hasProductService())
                {
                	log.debug("switching to Radio source for device {}", getFriendlyName());
                    getProductService().switchToSource("Radio");
                }
                return getRadioServiceBridge().playStream(playRequest.streamUrl, playRequest.streamMetadata);
            }
            catch (Exception e)
            {
                setRadioPlayUnsupported(true);
                log.warn("OpenHome Radio play failed on {} ({}); falling back to AVTransport", getFriendlyName(), FailureReason.of(e));
            }
        }
        Upnp_AVTransportBridge bridge = getAvTransportBridge();
        if (bridge != null)
        {
            bridge.play(playRequest.streamUrl, playRequest.streamMetadata);
            return true;
        }
        log.warn("{} has neither a working OpenHome Radio service nor AVTransport", getFriendlyName());
        return false;
    }
}
