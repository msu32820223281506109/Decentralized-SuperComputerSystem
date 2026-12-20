const DECIMAL_SCALE = 10n ** 12n;
const DECIMAL = /^([+-]?)(\d*)(?:\.(\d*))?$/;

function decimalUnits(value) {
  const match = value?.trim().match(DECIMAL);
  if (!match || !(match[2] || match[3])) return null;

  const [ , sign, rawWhole, rawFraction = '' ] = match;
  const whole = rawWhole.replace(/^0+/, '');
  const fraction = rawFraction.replace(/0+$/, '');
  // Up to 200 values must add to a partial with at most 48 integer digits.
  if (whole.length > 45 || fraction.length > 12) return null;

  const units = BigInt(whole || '0') * DECIMAL_SCALE + BigInt(fraction.padEnd(12, '0'));
  return sign === '-' ? -units : units;
}

function printDecimal(units) {
  const positive = units < 0n ? -units : units;
  const whole = positive / DECIMAL_SCALE;
  const fraction = (positive % DECIMAL_SCALE).toString().padStart(12, '0').replace(/0+$/, '');
  return `${units < 0n ? '-' : ''}${whole}${fraction ? `.${fraction}` : ''}`;
}

export function aggregate(rows, operation) {
  const groups = new Map();
  for (const { group, value } of rows) {
    if (!groups.has(group)) groups.set(group, { group, rowCount: 0, numericCount: 0, units: 0n });
    const partial = groups.get(group);
    partial.rowCount += 1;

    const units = operation === 'COUNT' ? null : decimalUnits(value);
    if (units !== null) {
      partial.numericCount += 1;
      partial.units += units;
    }
  }
  return [...groups.values()].map(({ units, ...counts }) => ({ ...counts, sum: printDecimal(units) }));
}
