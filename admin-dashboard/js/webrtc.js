window.WebRtcSessionManager = (function () {
  class WebRtcSessionManager {
    constructor(socket, callbacks = {}) {
      this.socket = socket;
      this.callbacks = callbacks;
      // Map<sessionId, { pc, type, deviceId, pendingCandidates, statsTimer, prevBytes, prevTimestamp, stream }>
      this.peers = new Map();
      this.audioCtx = null;
      this.analyser = null;
      this.audioSource = null;
      this.vizFrameId = null;
      this.bindSignaling();
    }

    bindSignaling() {
      this.socket.on('webrtc:offer', async (payload) => {
        try {
          await this.handleRemoteOffer(payload);
        } catch (err) {
          console.error('[webrtc] Error handling offer:', err);
          this.callbacks.onError?.(payload.sessionId, err.message);
        }
      });

      this.socket.on('webrtc:ice-candidate', async (payload) => {
        try {
          await this.handleRemoteIceCandidate(payload);
        } catch (err) {
          console.error('[webrtc] Error adding ICE candidate:', err);
        }
      });
    }

    prepareSession({ sessionId, deviceId, type, iceServers }) {
      this.closeSession(sessionId);

      const pc = new RTCPeerConnection({
        iceServers: iceServers && iceServers.length > 0
          ? iceServers
          : [{ urls: ['stun:stun.l.google.com:19302'] }],
        iceCandidatePoolSize: 2,
      });

      const entry = {
        pc,
        sessionId,
        deviceId,
        type,
        pendingCandidates: [],
        statsTimer: null,
        prevBytes: 0,
        prevTimestamp: 0,
        stream: null,
      };
      this.peers.set(sessionId, entry);

      pc.onicecandidate = (event) => {
        if (event.candidate) {
          this.socket.emit('webrtc:ice-candidate', {
            sessionId,
            candidate: event.candidate.candidate,
            sdpMid: event.candidate.sdpMid,
            sdpMLineIndex: event.candidate.sdpMLineIndex,
          });
        }
      };

      pc.onconnectionstatechange = () => {
        const state = pc.connectionState;
        this.callbacks.onStateChange?.(sessionId, type, state);
        if (state === 'connected') {
          this.startStatsPolling(entry);
        } else if (state === 'failed' || state === 'closed') {
          this.stopStatsPolling(entry);
        }
      };

      pc.ontrack = (event) => {
        const stream = event.streams && event.streams[0] ? event.streams[0] : new MediaStream([event.track]);
        entry.stream = stream;
        this.callbacks.onTrack?.(sessionId, type, stream);
      };

      return entry;
    }

    async handleRemoteOffer(payload) {
      const { sessionId, deviceId, sdp, type } = payload;
      if (!sessionId || !sdp) return;

      let entry = this.peers.get(sessionId);
      if (!entry) {
        const sessionInfo = this.callbacks.getSessionInfo?.(sessionId);
        const iceServers = sessionInfo?.iceServers || [{ urls: ['stun:stun.l.google.com:19302'] }];
        entry = this.prepareSession({
          sessionId,
          deviceId: deviceId || sessionInfo?.deviceId,
          type: sessionInfo?.type || 'camera',
          iceServers,
        });
      }

      await entry.pc.setRemoteDescription(new RTCSessionDescription({ type: type || 'offer', sdp }));

      // Flush buffered ICE candidates that arrived before the offer
      for (const cand of entry.pendingCandidates) {
        await entry.pc.addIceCandidate(cand);
      }
      entry.pendingCandidates = [];

      const answer = await entry.pc.createAnswer();
      await entry.pc.setLocalDescription(answer);

      this.socket.emit('webrtc:answer', {
        sessionId,
        type: answer.type,
        sdp: answer.sdp,
      });
    }

    async handleRemoteIceCandidate(payload) {
      const { sessionId, candidate, sdpMid, sdpMLineIndex } = payload;
      const entry = this.peers.get(sessionId);
      if (!entry || !candidate) return;

      const iceCandidate = new RTCIceCandidate({ candidate, sdpMid, sdpMLineIndex });
      if (entry.pc.remoteDescription && entry.pc.remoteDescription.type) {
        await entry.pc.addIceCandidate(iceCandidate);
      } else {
        entry.pendingCandidates.push(iceCandidate);
      }
    }

    startStatsPolling(entry) {
      this.stopStatsPolling(entry);
      entry.statsTimer = setInterval(async () => {
        if (!entry.pc || entry.pc.connectionState === 'closed') return;
        try {
          const stats = await entry.pc.getStats();
          let bytesReceived = 0;
          let width = 0;
          let height = 0;
          let fps = 0;
          let rttMs = null;
          let transportPath = 'direct';

          const candidateTypes = new Map();
          stats.forEach((report) => {
            if (report.type === 'local-candidate' || report.type === 'remote-candidate') {
              candidateTypes.set(report.id, report.candidateType);
            }
          });

          stats.forEach((report) => {
            if (report.type === 'inbound-rtp' && (report.kind === 'video' || report.kind === 'audio')) {
              bytesReceived += report.bytesReceived || 0;
              if (report.kind === 'video') {
                width = report.frameWidth || width;
                height = report.frameHeight || height;
                fps = report.framesPerSecond || fps;
              }
            }
            if (report.type === 'candidate-pair' && report.state === 'succeeded' && report.nominated) {
              if (typeof report.currentRoundTripTime === 'number') {
                rttMs = Math.round(report.currentRoundTripTime * 1000);
              }
              const localType = candidateTypes.get(report.localCandidateId);
              const remoteType = candidateTypes.get(report.remoteCandidateId);
              if (localType === 'relay' || remoteType === 'relay') {
                transportPath = 'TURN relay';
              }
            }
          });

          const now = Date.now();
          let kbps = 0;
          if (entry.prevTimestamp > 0 && now > entry.prevTimestamp) {
            const deltaBytes = Math.max(0, bytesReceived - entry.prevBytes);
            const deltaSec = (now - entry.prevTimestamp) / 1000;
            kbps = Math.round((deltaBytes * 8) / (deltaSec * 1000));
          }
          entry.prevBytes = bytesReceived;
          entry.prevTimestamp = now;

          this.callbacks.onStats?.(entry.sessionId, entry.type, {
            kbps,
            width,
            height,
            fps: Math.round(fps || 0),
            rttMs,
            transportPath,
          });
        } catch (_) {
          // ignore transient stats error
        }
      }, 2000);
    }

    stopStatsPolling(entry) {
      if (entry.statsTimer) {
        clearInterval(entry.statsTimer);
        entry.statsTimer = null;
      }
    }

    /**
     * Real Web Audio API visualizer driven exclusively by incoming live WebRTC audio MediaStream.
     */
    attachAudioVisualizer(stream, canvasEl) {
      this.detachAudioVisualizer(canvasEl);
      if (!stream || !canvasEl) return;

      const AudioCtx = window.AudioContext || window.webkitAudioContext;
      if (!AudioCtx) return;

      this.audioCtx = new AudioCtx();
      this.analyser = this.audioCtx.createAnalyser();
      this.analyser.fftSize = 256;
      this.analyser.smoothingTimeConstant = 0.78;

      this.audioSource = this.audioCtx.createMediaStreamSource(stream);
      this.audioSource.connect(this.analyser);

      const ctx = canvasEl.getContext('2d');
      const bufferLength = this.analyser.frequencyBinCount;
      const dataArray = new Uint8Array(bufferLength);

      const draw = () => {
        this.vizFrameId = requestAnimationFrame(draw);
        this.analyser.getByteTimeDomainData(dataArray);

        const w = canvasEl.width;
        const h = canvasEl.height;
        ctx.fillStyle = '#0D0D0D';
        ctx.fillRect(0, 0, w, h);

        ctx.lineWidth = 2;
        ctx.strokeStyle = '#60A5FA';
        ctx.beginPath();

        const sliceWidth = w / bufferLength;
        let x = 0;
        for (let i = 0; i < bufferLength; i++) {
          const v = dataArray[i] / 128.0;
          const y = (v * h) / 2;
          if (i === 0) ctx.moveTo(x, y);
          else ctx.lineTo(x, y);
          x += sliceWidth;
        }
        ctx.lineTo(w, h / 2);
        ctx.stroke();
      };
      draw();
    }

    detachAudioVisualizer(canvasEl) {
      if (this.vizFrameId) {
        cancelAnimationFrame(this.vizFrameId);
        this.vizFrameId = null;
      }
      if (this.audioSource) {
        try { this.audioSource.disconnect(); } catch (_) {}
        this.audioSource = null;
      }
      if (this.audioCtx) {
        try { this.audioCtx.close(); } catch (_) {}
        this.audioCtx = null;
      }
      this.analyser = null;

      if (canvasEl) {
        const ctx = canvasEl.getContext('2d');
        ctx.fillStyle = '#0D0D0D';
        ctx.fillRect(0, 0, canvasEl.width, canvasEl.height);
        ctx.strokeStyle = '#333333';
        ctx.lineWidth = 1;
        ctx.beginPath();
        ctx.moveTo(0, canvasEl.height / 2);
        ctx.lineTo(canvasEl.width, canvasEl.height / 2);
        ctx.stroke();
      }
    }

    closeSession(sessionId) {
      const entry = this.peers.get(sessionId);
      if (!entry) return;
      this.stopStatsPolling(entry);
      try {
        entry.pc.ontrack = null;
        entry.pc.onicecandidate = null;
        entry.pc.onconnectionstatechange = null;
        entry.pc.close();
      } catch (_) {}
      this.peers.delete(sessionId);
    }

    closeAll() {
      for (const sessionId of Array.from(this.peers.keys())) {
        this.closeSession(sessionId);
      }
    }
  }

  return WebRtcSessionManager;
})();
