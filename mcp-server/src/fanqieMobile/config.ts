export interface KeyInfo {
  key?: ArrayBuffer;
  keyver?: number;
}

export interface DeviceConfig {
  install_id: string;
  device_id: string;
  device_type?: string;
  device_brand?: string;
  key_info?: KeyInfo;
}

// b64decode("rCXGfd2POMGzeiNIgo4iLg==")
export const shared_key: ArrayBuffer = new Uint8Array([
  172, 37, 198, 125, 221, 143, 56, 193, 179, 122, 35, 72, 130, 142, 34, 46,
]).buffer;

export const defaultConfig: DeviceConfig = {
  install_id: "",
  device_id: "",
  device_type: "P30",
  device_brand: "realme",
};
