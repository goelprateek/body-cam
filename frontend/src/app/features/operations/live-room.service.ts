import { Injectable, OnDestroy, signal } from '@angular/core';
import {
  AudioCaptureOptions,
  ConnectionState,
  RemoteAudioTrack,
  RemoteParticipant,
  RemoteVideoTrack,
  Room,
  RoomEvent,
  Track
} from 'livekit-client';
import { LiveKitTokenResponse } from './operator.models';

export interface LiveRoomRemoteParticipant {
  id: string;
  name: string;
  videoTrack: RemoteVideoTrack | null;
  audioTrack: RemoteAudioTrack | null;
}

export interface AudioDeviceOption {
  deviceId: string;
  label: string;
  kind: 'audioinput' | 'audiooutput';
}

export type MicPermissionState = 'prompt' | 'granted' | 'denied' | 'unavailable';

@Injectable({ providedIn: 'root' })
export class LiveRoomService implements OnDestroy {
  readonly sessionId = signal<string | null>(null);
  readonly roomName = signal<string | null>(null);
  readonly connectionLabel = signal('Idle');
  readonly lastEvent = signal('Waiting for operator to join a live room');
  readonly participantNames = signal<string[]>([]);
  readonly remoteParticipants = signal<LiveRoomRemoteParticipant[]>([]);
  readonly remoteVideoTrack = signal<RemoteVideoTrack | null>(null);
  readonly remoteAudioTrack = signal<RemoteAudioTrack | null>(null);
  readonly focusParticipant = signal<string | null>(null);
  readonly error = signal<string | null>(null);

  readonly isConnected = signal(false);
  readonly micEnabled = signal(false);
  readonly micAvailable = signal(false);
  readonly micBusy = signal(false);
  readonly micPermissionState = signal<MicPermissionState>('prompt');
  readonly micUnavailableReason = signal<string | null>(null);
  readonly micError = signal<string | null>(null);
  readonly isLocalSpeaking = signal(false);

  readonly audioDevicesSupported = signal(true);
  readonly speakerSelectionSupported = signal(false);
  readonly audioInputDevices = signal<AudioDeviceOption[]>([]);
  readonly audioOutputDevices = signal<AudioDeviceOption[]>([]);
  readonly selectedAudioInputId = signal<string>('');
  readonly selectedAudioOutputId = signal<string>('');
  readonly speakerMuted = signal(false);
  readonly echoCancellation = signal(true);
  readonly noiseSuppression = signal(true);
  readonly autoGainControl = signal(true);
  readonly audioPlaybackBlocked = signal(false);

  private room: Room | null = null;
  private permissionStatus: PermissionStatus | null = null;
  private readonly handleDeviceChange = () => {
    void this.refreshAudioDevices(false);
  };
  private readonly handlePermissionChange = () => {
    this.syncPermissionStatus();
    void this.refreshAudioDevices(false);
  };

  constructor() {
    const supported =
      typeof window !== 'undefined' &&
      window.isSecureContext &&
      typeof navigator !== 'undefined' &&
      !!navigator.mediaDevices?.enumerateDevices;
    this.audioDevicesSupported.set(supported);

    const canSelectSink =
      typeof HTMLMediaElement !== 'undefined' &&
      'setSinkId' in HTMLMediaElement.prototype;
    this.speakerSelectionSupported.set(canSelectSink);

    if (supported && navigator.mediaDevices?.addEventListener) {
      navigator.mediaDevices.addEventListener('devicechange', this.handleDeviceChange);
    }

    void this.initPermissionWatcher();
    void this.refreshAudioDevices(false);
  }

  ngOnDestroy(): void {
    this.disconnect();
    if (typeof navigator !== 'undefined' && navigator.mediaDevices?.removeEventListener) {
      navigator.mediaDevices.removeEventListener('devicechange', this.handleDeviceChange);
    }
    if (this.permissionStatus) {
      this.permissionStatus.removeEventListener('change', this.handlePermissionChange);
      this.permissionStatus = null;
    }
  }

  async connect(
    sessionId: string,
    participantName: string,
    tokenResponse: LiveKitTokenResponse
  ): Promise<void> {
    this.disconnect();

    const room = new Room({
      adaptiveStream: true,
      dynacast: true
    });

    this.room = room;
    this.sessionId.set(sessionId);
    this.roomName.set(tokenResponse.roomName);
    this.connectionLabel.set('Connecting');
    this.lastEvent.set(`Joining ${tokenResponse.roomName} as ${participantName}`);
    this.error.set(null);
    this.micError.set(null);
    this.micEnabled.set(false);
    this.isLocalSpeaking.set(false);
    this.isConnected.set(false);

    room.on(RoomEvent.Connected, () => {
      this.isConnected.set(true);
      this.connectionLabel.set('Live');
      this.lastEvent.set('Connected to LiveKit room');
      this.audioPlaybackBlocked.set(!room.canPlaybackAudio);
      this.syncLocalMicState(room);
      this.syncRemoteState();

      const outputId = this.selectedAudioOutputId();
      if (outputId && this.speakerSelectionSupported()) {
        void room.switchActiveDevice('audiooutput', outputId).catch(() => undefined);
      }
      void this.refreshAudioDevices(false);
    });

    room.on(RoomEvent.ConnectionStateChanged, (state) => {
      this.isConnected.set(state === ConnectionState.Connected);
      this.connectionLabel.set(this.mapConnectionState(state));
    });

    room.on(RoomEvent.Reconnecting, () => {
      this.isConnected.set(false);
      this.connectionLabel.set('Reconnecting');
      this.lastEvent.set('Live stream is reconnecting');
    });

    room.on(RoomEvent.Reconnected, () => {
      this.isConnected.set(true);
      this.connectionLabel.set('Live');
      this.lastEvent.set('Live stream reconnected');
      this.syncLocalMicState(room);
      this.syncRemoteState();
    });

    room.on(RoomEvent.ParticipantConnected, (participant) => {
      this.focusParticipant.set(this.participantLabel(participant));
      this.lastEvent.set(`${this.participantLabel(participant)} joined the room`);
      this.syncRemoteState();
    });

    room.on(RoomEvent.ParticipantDisconnected, (participant) => {
      this.lastEvent.set(`${this.participantLabel(participant)} left the room`);
      this.syncRemoteState();
    });

    room.on(RoomEvent.TrackPublished, (publication, participant) => {
      if (!publication.isSubscribed) {
        publication.setSubscribed(true);
      }

      this.lastEvent.set(
        `${this.participantLabel(participant)} announced ${publication.kind} track`
      );
      this.syncRemoteState();
    });

    room.on(RoomEvent.TrackSubscribed, (track, _publication, participant) => {
      this.lastEvent.set(`${this.participantLabel(participant)} published ${track.kind}`);
      this.syncRemoteState();
    });

    room.on(RoomEvent.TrackSubscriptionFailed, (trackSid, participant, error) => {
      this.error.set(
        `Failed to subscribe to ${this.participantLabel(participant)} track ${trackSid}: ${this.formatError(error)}`
      );
      this.lastEvent.set(`Unable to subscribe to ${this.participantLabel(participant)} media`);
      this.syncRemoteState();
    });

    room.on(RoomEvent.TrackUnsubscribed, (track) => {
      this.lastEvent.set(`Remote ${track.kind} track stopped`);
      this.syncRemoteState();
    });

    room.on(RoomEvent.LocalTrackPublished, () => {
      this.syncLocalMicState(room);
    });

    room.on(RoomEvent.LocalTrackUnpublished, () => {
      this.syncLocalMicState(room);
    });

    room.on(RoomEvent.TrackMuted, (_publication, participant) => {
      if (participant.identity === room.localParticipant.identity) {
        this.syncLocalMicState(room);
      }
    });

    room.on(RoomEvent.TrackUnmuted, (_publication, participant) => {
      if (participant.identity === room.localParticipant.identity) {
        this.syncLocalMicState(room);
      }
    });

    room.on(RoomEvent.ActiveSpeakersChanged, (speakers) => {
      const localIdentity = room.localParticipant.identity;
      const speaking =
        this.micEnabled() &&
        speakers.some((speaker) => speaker.identity === localIdentity);
      this.isLocalSpeaking.set(speaking);
    });

    room.on(RoomEvent.AudioPlaybackStatusChanged, () => {
      this.audioPlaybackBlocked.set(!room.canPlaybackAudio);
    });

    room.on(RoomEvent.MediaDevicesError, (error) => {
      this.handleMicrophoneFailure(error);
      this.syncLocalMicState(room);
    });

    room.on(RoomEvent.Disconnected, () => {
      this.isConnected.set(false);
      this.micEnabled.set(false);
      this.micBusy.set(false);
      this.isLocalSpeaking.set(false);
      this.audioPlaybackBlocked.set(false);
      this.connectionLabel.set('Offline');
      this.lastEvent.set('Disconnected from live room');
    });

    try {
      await room.connect(tokenResponse.liveKitUrl, tokenResponse.token);
      this.isConnected.set(room.state === ConnectionState.Connected);
      this.audioPlaybackBlocked.set(!room.canPlaybackAudio);
      this.syncLocalMicState(room);
      this.syncRemoteState();
    } catch (error) {
      this.error.set(this.formatError(error));
      this.connectionLabel.set('Connection failed');
      this.isConnected.set(false);
      this.micEnabled.set(false);
      room.disconnect();
      this.room = null;
      throw error;
    }
  }

  disconnect(): void {
    if (this.room) {
      this.room.disconnect();
      this.room = null;
    }

    this.sessionId.set(null);
    this.roomName.set(null);
    this.connectionLabel.set('Idle');
    this.lastEvent.set('Waiting for operator to join a live room');
    this.participantNames.set([]);
    this.remoteParticipants.set([]);
    this.remoteVideoTrack.set(null);
    this.remoteAudioTrack.set(null);
    this.focusParticipant.set(null);
    this.error.set(null);
    this.isConnected.set(false);
    this.micEnabled.set(false);
    this.micBusy.set(false);
    this.isLocalSpeaking.set(false);
    this.micError.set(null);
    this.audioPlaybackBlocked.set(false);
  }

  async refreshAudioDevices(requestPermission = false): Promise<void> {
    if (!this.audioDevicesSupported()) {
      this.micAvailable.set(false);
      this.micPermissionState.set('unavailable');
      this.micEnabled.set(false);
      this.audioInputDevices.set([]);
      this.audioOutputDevices.set([]);
      this.micUnavailableReason.set(
        'Microphone access requires HTTPS or localhost.'
      );
      return;
    }

    if (requestPermission && navigator.mediaDevices.getUserMedia) {
      try {
        const probeStream = await navigator.mediaDevices.getUserMedia({ audio: true });
        probeStream.getTracks().forEach((track) => track.stop());
        this.micPermissionState.set('granted');
        this.micError.set(null);
      } catch (error) {
        this.handleMicrophoneFailure(error);
      }
    }

    try {
      const devices = await navigator.mediaDevices.enumerateDevices();
      const rawInputs = devices.filter((device) => device.kind === 'audioinput');
      const rawOutputs = devices.filter((device) => device.kind === 'audiooutput');

      const mappedInputs: AudioDeviceOption[] = rawInputs.map((device, index) => ({
        deviceId: device.deviceId,
        label:
          device.label?.trim() ||
          (index === 0 ? 'Default Microphone' : `Microphone ${index + 1}`),
        kind: 'audioinput'
      }));

      const mappedOutputs: AudioDeviceOption[] = rawOutputs.map((device, index) => ({
        deviceId: device.deviceId,
        label:
          device.label?.trim() ||
          (index === 0 ? 'Default Speaker' : `Speaker ${index + 1}`),
        kind: 'audiooutput'
      }));

      this.audioInputDevices.set(mappedInputs);
      this.audioOutputDevices.set(mappedOutputs);

      const currentInput = this.selectedAudioInputId();
      if (!mappedInputs.some((device) => device.deviceId === currentInput)) {
        this.selectedAudioInputId.set(mappedInputs[0]?.deviceId ?? '');
      }

      const currentOutput = this.selectedAudioOutputId();
      if (!mappedOutputs.some((device) => device.deviceId === currentOutput)) {
        this.selectedAudioOutputId.set(mappedOutputs[0]?.deviceId ?? '');
      }

      const permission = this.micPermissionState();
      if (mappedInputs.length === 0) {
        this.micAvailable.set(false);
        this.micUnavailableReason.set('No microphone detected on this device.');
        if (this.micEnabled()) {
          await this.setMicrophoneEnabled(false);
        } else {
          this.micEnabled.set(false);
        }
      } else if (permission === 'denied') {
        this.micAvailable.set(false);
        this.micEnabled.set(false);
        this.micUnavailableReason.set(
          'Microphone permission is blocked in browser settings.'
        );
      } else {
        this.micAvailable.set(true);
        this.micUnavailableReason.set(null);
      }
    } catch (error) {
      this.micAvailable.set(false);
      this.micEnabled.set(false);
      this.micUnavailableReason.set(this.formatError(error));
    }
  }

  async toggleMicrophone(): Promise<boolean> {
    return this.setMicrophoneEnabled(!this.micEnabled());
  }

  async setMicrophoneEnabled(enabled: boolean): Promise<boolean> {
    const room = this.room;

    if (!enabled) {
      this.micBusy.set(true);
      try {
        if (room && room.state === ConnectionState.Connected) {
          await room.localParticipant.setMicrophoneEnabled(false);
        }
      } catch {
        // Ensure local UI always transitions cleanly to muted
      } finally {
        this.micEnabled.set(false);
        this.isLocalSpeaking.set(false);
        this.micBusy.set(false);
      }
      if (room) {
        this.lastEvent.set('Operator microphone muted');
      }
      return true;
    }

    if (!room || room.state !== ConnectionState.Connected) {
      this.micEnabled.set(false);
      this.micError.set('Join a live session before enabling voice.');
      return false;
    }

    if (!this.audioDevicesSupported()) {
      this.micEnabled.set(false);
      this.micAvailable.set(false);
      this.micError.set(
        this.micUnavailableReason() || 'Microphone is not supported in this browser context.'
      );
      return false;
    }

    if (this.audioInputDevices().length === 0) {
      await this.refreshAudioDevices(false);
    }

    if (this.audioInputDevices().length === 0) {
      this.micEnabled.set(false);
      this.micAvailable.set(false);
      this.micUnavailableReason.set('No microphone detected on this device.');
      this.micError.set('No microphone detected on this device.');
      return false;
    }

    if (this.micPermissionState() === 'denied') {
      this.micEnabled.set(false);
      this.micAvailable.set(false);
      this.micError.set('Microphone permission is blocked in browser settings.');
      return false;
    }

    this.micBusy.set(true);
    this.micError.set(null);

    try {
      const options: AudioCaptureOptions = {
        echoCancellation: this.echoCancellation(),
        noiseSuppression: this.noiseSuppression(),
        autoGainControl: this.autoGainControl()
      };
      const selectedInput = this.selectedAudioInputId();
      if (selectedInput) {
        options.deviceId = selectedInput;
      }

      const publication = await room.localParticipant.setMicrophoneEnabled(true, options);
      const isLive = Boolean(publication && room.localParticipant.isMicrophoneEnabled);

      if (!isLive) {
        this.micEnabled.set(false);
        this.micError.set('Unable to activate microphone track.');
        return false;
      }

      this.micPermissionState.set('granted');
      this.micAvailable.set(true);
      this.micUnavailableReason.set(null);
      this.micEnabled.set(true);
      this.lastEvent.set('Operator microphone live');
      void this.refreshAudioDevices(false);
      return true;
    } catch (error) {
      this.handleMicrophoneFailure(error);
      this.micEnabled.set(false);
      return false;
    } finally {
      this.micBusy.set(false);
    }
  }

  async selectAudioInput(deviceId: string): Promise<void> {
    this.selectedAudioInputId.set(deviceId);
    this.micError.set(null);

    if (this.room && this.room.state === ConnectionState.Connected && this.micEnabled()) {
      this.micBusy.set(true);
      try {
        const switched = await this.room.switchActiveDevice('audioinput', deviceId);
        if (!switched) {
          this.micError.set('Unable to switch to the selected microphone.');
        }
      } catch (error) {
        this.handleMicrophoneFailure(error);
      } finally {
        this.micBusy.set(false);
      }
    }
  }

  async selectAudioOutput(deviceId: string): Promise<void> {
    this.selectedAudioOutputId.set(deviceId);

    if (this.room && this.speakerSelectionSupported()) {
      try {
        await this.room.switchActiveDevice('audiooutput', deviceId);
      } catch (error) {
        this.micError.set(this.formatError(error));
      }
    }
  }

  async updateAudioProcessing(
    patch: Partial<{
      echoCancellation: boolean;
      noiseSuppression: boolean;
      autoGainControl: boolean;
    }>
  ): Promise<void> {
    if (patch.echoCancellation !== undefined) {
      this.echoCancellation.set(patch.echoCancellation);
    }
    if (patch.noiseSuppression !== undefined) {
      this.noiseSuppression.set(patch.noiseSuppression);
    }
    if (patch.autoGainControl !== undefined) {
      this.autoGainControl.set(patch.autoGainControl);
    }

    if (this.room && this.room.state === ConnectionState.Connected && this.micEnabled()) {
      await this.setMicrophoneEnabled(false);
      await this.setMicrophoneEnabled(true);
    }
  }

  toggleSpeakerMute(): void {
    this.speakerMuted.update((muted) => !muted);
  }

  async resumeAudioPlayback(): Promise<void> {
    const room = this.room;
    if (!room) {
      return;
    }

    try {
      await room.startAudio();
      this.audioPlaybackBlocked.set(!room.canPlaybackAudio);
    } catch {
      this.audioPlaybackBlocked.set(!room.canPlaybackAudio);
    }
  }

  private async initPermissionWatcher(): Promise<void> {
    if (typeof navigator === 'undefined' || !navigator.permissions?.query) {
      return;
    }

    try {
      const status = await navigator.permissions.query({
        name: 'microphone' as PermissionName
      });
      this.permissionStatus = status;
      this.syncPermissionStatus();
      status.addEventListener('change', this.handlePermissionChange);
    } catch {
      // Safari / browsers without microphone permission descriptor fall back to prompt
    }
  }

  private syncPermissionStatus(): void {
    const state = this.permissionStatus?.state;
    if (state === 'granted' || state === 'denied' || state === 'prompt') {
      this.micPermissionState.set(state);
      if (state === 'denied') {
        this.micAvailable.set(false);
        this.micEnabled.set(false);
        this.micUnavailableReason.set(
          'Microphone permission is blocked in browser settings.'
        );
      }
    }
  }

  private syncLocalMicState(room: Room): void {
    if (this.room !== room) {
      return;
    }
    const micLive = room.localParticipant.isMicrophoneEnabled && this.micAvailable();
    this.micEnabled.set(micLive);
    if (!micLive) {
      this.isLocalSpeaking.set(false);
    }
  }

  private handleMicrophoneFailure(error: unknown): void {
    const domErrorName =
      error && typeof error === 'object' && 'name' in error
        ? String((error as { name?: unknown }).name ?? '')
        : '';

    if (domErrorName === 'NotFoundError' || domErrorName === 'DevicesNotFoundError') {
      this.micAvailable.set(false);
      this.micEnabled.set(false);
      this.micUnavailableReason.set('No microphone detected on this device.');
      this.micError.set('No microphone detected on this device.');
      return;
    }

    if (
      domErrorName === 'NotAllowedError' ||
      domErrorName === 'PermissionDeniedError' ||
      domErrorName === 'SecurityError'
    ) {
      this.micPermissionState.set('denied');
      this.micAvailable.set(false);
      this.micEnabled.set(false);
      this.micUnavailableReason.set(
        'Microphone permission is blocked in browser settings.'
      );
      this.micError.set('Microphone access was blocked by your browser.');
      return;
    }

    if (domErrorName === 'NotReadableError' || domErrorName === 'TrackStartError') {
      this.micEnabled.set(false);
      this.micError.set(
        'Microphone is in use by another application or could not be opened.'
      );
      return;
    }

    this.micEnabled.set(false);
    this.micError.set(this.formatError(error));
  }

  private syncRemoteState(): void {
    const room = this.room;
    if (!room) {
      this.participantNames.set([]);
      return;
    }

    const participants = [...room.remoteParticipants.values()];
    this.participantNames.set(
      participants.map((participant) => this.participantLabel(participant))
    );

    const remoteParticipants: LiveRoomRemoteParticipant[] = [];

    for (const participant of participants) {
      let videoTrack: RemoteVideoTrack | null = null;
      let audioTrack: RemoteAudioTrack | null = null;

      for (const publication of participant.trackPublications.values()) {
        if (!publication.isSubscribed) {
          publication.setSubscribed(true);
        }

        const track = publication.track;
        if (!track) {
          continue;
        }

        if (track.kind === Track.Kind.Video) {
          videoTrack = track as RemoteVideoTrack;
        }

        if (track.kind === Track.Kind.Audio) {
          audioTrack = track as RemoteAudioTrack;
        }
      }

      remoteParticipants.push({
        id: participant.identity,
        name: this.participantLabel(participant),
        videoTrack,
        audioTrack
      });
    }

    const featuredParticipant =
      remoteParticipants.find((candidate) => candidate.videoTrack) ??
      remoteParticipants.find((candidate) => candidate.audioTrack) ??
      null;

    this.remoteParticipants.set(remoteParticipants);
    this.remoteVideoTrack.set(featuredParticipant?.videoTrack ?? null);
    this.remoteAudioTrack.set(featuredParticipant?.audioTrack ?? null);
    this.focusParticipant.set(featuredParticipant?.name ?? null);
  }

  private participantLabel(participant: RemoteParticipant): string {
    return participant.name || participant.identity;
  }

  private mapConnectionState(state: ConnectionState): string {
    switch (state) {
      case ConnectionState.Connected:
        return 'Live';
      case ConnectionState.Connecting:
        return 'Connecting';
      case ConnectionState.Reconnecting:
        return 'Reconnecting';
      case ConnectionState.Disconnected:
        return 'Offline';
      default:
        return 'Idle';
    }
  }

  private formatError(error: unknown): string {
    if (error instanceof Error) {
      return error.message;
    }

    return 'Unable to connect to live room';
  }
}
