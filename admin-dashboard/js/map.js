window.LiveLocationMap = (function () {
  class LiveLocationMap {
    constructor(containerId) {
      this.containerId = containerId;
      this.map = null;
      this.marker = null;
      this.accuracyCircle = null;
    }

    ensureInitialized() {
      if (this.map) {
        this.map.invalidateSize();
        return;
      }
      if (typeof window.L === 'undefined') {
        return;
      }
      this.map = window.L.map(this.containerId, {
        zoomControl: true,
        attributionControl: true,
      }).setView([20.5937, 78.9629], 3);

      window.L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
        maxZoom: 19,
        attribution: '&copy; OpenStreetMap contributors',
      }).addTo(this.map);
    }

    updatePosition({ latitude, longitude, accuracy, deviceName, updatedText }) {
      this.ensureInitialized();
      if (!this.map) return;

      const latLng = [latitude, longitude];
      if (!this.marker) {
        this.marker = window.L.marker(latLng).addTo(this.map);
        this.map.setView(latLng, 16);
      } else {
        this.marker.setLatLng(latLng);
        this.map.panTo(latLng);
      }

      const popupLabel = `<strong>${deviceName || 'Device'}</strong><br>${latitude.toFixed(6)}, ${longitude.toFixed(6)}${
        accuracy != null ? `<br>&plusmn;${Math.round(accuracy)} m` : ''
      }${updatedText ? `<br>${updatedText}` : ''}`;
      this.marker.bindPopup(popupLabel);

      if (accuracy != null && Number.isFinite(accuracy)) {
        if (!this.accuracyCircle) {
          this.accuracyCircle = window.L.circle(latLng, {
            radius: accuracy,
            color: '#2563EB',
            fillColor: '#60A5FA',
            fillOpacity: 0.18,
            weight: 1.5,
          }).addTo(this.map);
        } else {
          this.accuracyCircle.setLatLng(latLng);
          this.accuracyCircle.setRadius(accuracy);
        }
      }
    }

    clear() {
      if (!this.map) return;
      if (this.marker) {
        this.map.removeLayer(this.marker);
        this.marker = null;
      }
      if (this.accuracyCircle) {
        this.map.removeLayer(this.accuracyCircle);
        this.accuracyCircle = null;
      }
    }

    invalidate() {
      if (this.map) {
        setTimeout(() => this.map.invalidateSize(), 60);
      }
    }
  }

  return LiveLocationMap;
})();
