import { CommonModule } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { Router, RouterModule } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { OperatorApiService } from '@features/operations/operator-api.service';
import { RecordingMetadataRequest } from '@features/operations/operator.models';

@Component({
  selector: 'app-audio-upload-page',
  standalone: true,
  imports: [
    CommonModule,
    RouterModule,
    MatButtonModule,
    MatCardModule,
    MatIconModule,
    MatProgressBarModule,
    MatSnackBarModule
  ],
  templateUrl: './audio-upload-page.component.html',
  styleUrl: './audio-upload-page.component.scss'
})
export class AudioUploadPageComponent {
  readonly api = inject(OperatorApiService);
  private readonly router = inject(Router);
  private readonly snackBar = inject(MatSnackBar);

  readonly workerName = signal('Audio Transcript Intake');
  readonly referenceNumber = signal(this.defaultReferenceNumber());
  readonly selectedFile = signal<File | null>(null);
  readonly selectedFileName = signal('');
  readonly detectedDurationSeconds = signal<number | null>(null);
  readonly shouldGenerateTranscript = signal(true);
  readonly shouldOpenTranscriptReview = signal(true);
  readonly isResolvingDuration = signal(false);
  readonly isSubmitting = signal(false);
  readonly pageError = signal<string | null>(null);

  updateWorkerName(value: string): void {
    this.workerName.set(value);
  }

  updateReferenceNumber(value: string): void {
    this.referenceNumber.set(value);
  }

  setGenerateTranscript(value: boolean): void {
    this.shouldGenerateTranscript.set(value);
    if (!value) {
      this.shouldOpenTranscriptReview.set(false);
    }
  }

  setOpenTranscriptReview(value: boolean): void {
    this.shouldOpenTranscriptReview.set(value);
    if (value) {
      this.shouldGenerateTranscript.set(true);
    }
  }

  async onFileSelected(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement | null;
    const file = input?.files?.item(0) ?? null;

    this.selectedFile.set(file);
    this.selectedFileName.set(file?.name ?? '');
    this.detectedDurationSeconds.set(null);
    this.pageError.set(null);

    if (!file) {
      return;
    }

    this.isResolvingDuration.set(true);
    try {
      const durationSeconds = await this.resolveAudioDuration(file);
      this.detectedDurationSeconds.set(durationSeconds);
    } catch {
      this.detectedDurationSeconds.set(null);
      this.snackBar.open(
        'Audio selected. Duration could not be detected automatically, but upload can still continue.',
        'Close',
        { duration: 4500 }
      );
    } finally {
      this.isResolvingDuration.set(false);
    }
  }

  async submit(): Promise<void> {
    const file = this.selectedFile();
    const workerName = this.workerName().trim();
    const referenceNumber = this.referenceNumber().trim();

    if (!file) {
      this.pageError.set('Select an audio file to upload.');
      return;
    }

    if (!workerName || !referenceNumber) {
      this.pageError.set('Worker name and reference number are required.');
      return;
    }

    this.pageError.set(null);
    this.isSubmitting.set(true);

    let sessionId: string | null = null;
    let recordingId: string | null = null;
    const generateTranscript = this.shouldGenerateTranscript();
    const openTranscriptReview = this.shouldOpenTranscriptReview();
    try {
      const session = await this.api.createSession({
        workerName,
        referenceNumber
      });
      sessionId = session.id;

      const detectedDurationSeconds = this.detectedDurationSeconds();
      const recording = await this.api.uploadAudioRecording(
        session.id,
        file,
        detectedDurationSeconds,
        this.audioTimelineMetadata(session.startedAt, detectedDurationSeconds)
      );
      recordingId = recording.id;

      await this.api.endSession(session.id);

      if (generateTranscript) {
        await this.api.generateRecordingTranscript(recording.id, null);
      }

      this.snackBar.open(
        generateTranscript
          ? 'Audio uploaded and transcript generation started.'
          : 'Audio uploaded successfully.',
        'Close',
        { duration: 4000 }
      );

      this.resetForm();

      if (sessionId && openTranscriptReview) {
        await this.router.navigate(['/recordings', sessionId, 'transcript-review']);
        return;
      }

      if (sessionId && recordingId && generateTranscript) {
        await this.router.navigate(['/recordings', sessionId, 'transcript-review']);
        return;
      }

      await this.router.navigate(['/recordings']);
    } catch (error) {
      const message = this.api.explainError(error);
      this.pageError.set(message);

      if (sessionId && !recordingId) {
        this.snackBar.open(
          'Session was created but the audio upload did not complete. You can retry from this page.',
          'Close',
          { duration: 5000 }
        );
      }
    } finally {
      this.isSubmitting.set(false);
    }
  }


  private audioTimelineMetadata(
    sessionStartedAt: string | null,
    durationSeconds: number | null
  ): RecordingMetadataRequest | null {
    if (durationSeconds == null || durationSeconds <= 0) {
      return null;
    }

    const startedAt = sessionStartedAt ? new Date(sessionStartedAt) : new Date();
    const startIso = Number.isNaN(startedAt.getTime()) ? new Date().toISOString() : startedAt.toISOString();
    const durationMs = durationSeconds * 1000;
    const endedAt = new Date(new Date(startIso).getTime() + durationMs).toISOString();

    return {
      capturedAt: startIso,
      segmentSequence: 0,
      segmentStartedAt: startIso,
      segmentEndedAt: endedAt,
      sessionElapsedStartMs: 0,
      sessionElapsedEndMs: durationMs,
      cameraFacing: 'audio-upload',
      thermalEnabled: false,
      sensorPayload: {
        source: 'audio-upload'
      }
    };
  }
  private resetForm(): void {
    this.selectedFile.set(null);
    this.selectedFileName.set('');
    this.detectedDurationSeconds.set(null);
    this.workerName.set('Audio Transcript Intake');
    this.referenceNumber.set(this.defaultReferenceNumber());
    this.shouldGenerateTranscript.set(true);
    this.shouldOpenTranscriptReview.set(true);
  }

  private defaultReferenceNumber(): string {
    const now = new Date();
    const yyyy = now.getFullYear();
    const mm = String(now.getMonth() + 1).padStart(2, '0');
    const dd = String(now.getDate()).padStart(2, '0');
    const hh = String(now.getHours()).padStart(2, '0');
    const min = String(now.getMinutes()).padStart(2, '0');
    return `AUD-${yyyy}${mm}${dd}-${hh}${min}`;
  }

  private resolveAudioDuration(file: File): Promise<number | null> {
    return new Promise((resolve, reject) => {
      const objectUrl = URL.createObjectURL(file);
      const audio = document.createElement('audio');
      audio.preload = 'metadata';

      const cleanup = () => {
        URL.revokeObjectURL(objectUrl);
        audio.removeAttribute('src');
        audio.load();
      };

      audio.onloadedmetadata = () => {
        const rawDuration = audio.duration;
        cleanup();
        if (!Number.isFinite(rawDuration) || rawDuration <= 0) {
          resolve(null);
          return;
        }
        resolve(Math.max(1, Math.ceil(rawDuration)));
      };

      audio.onerror = () => {
        cleanup();
        reject(new Error('Unable to read audio metadata.'));
      };

      audio.src = objectUrl;
    });
  }
}
