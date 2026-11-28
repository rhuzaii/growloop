import qrcode from 'qrcode-generator';
import { useMemo } from 'react';

/** QR code of the public join URL (the QR contains the URL only — never a secret; 03 §4). */
export function QrCode({ value, label }: { value: string; label: string }) {
  const svg = useMemo(() => {
    const qr = qrcode(0, 'M');
    qr.addData(value);
    qr.make();
    return qr.createDataURL(6, 2);
  }, [value]);
  return (
    <figure className="inline-block text-center">
      <img src={svg} alt={label} width={180} height={180} className="rounded border border-gray-200" />
      <figcaption className="mt-2">
        <a className="text-sm text-brand-700 underline" href={svg} download="growloop-join-qr.gif">Download QR code</a>
      </figcaption>
    </figure>
  );
}
