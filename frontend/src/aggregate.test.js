import test from 'node:test';
import assert from 'node:assert/strict';
import { aggregate } from './aggregate.js';

test('keeps grouped decimal sums exact and counts invalid rows separately', () => {
  assert.deepEqual(aggregate([
    { group: 'Desk', value: '.1' }, { group: 'Desk', value: '0.20' }, { group: 'Desk', value: 'missing' },
    { group: 'Chair', value: '9007199254740993.000000000001' }, { group: 'Chair', value: '-.000000000002' },
  ], 'AVERAGE'), [
    { group: 'Desk', rowCount: 3, numericCount: 2, sum: '0.3' },
    { group: 'Chair', rowCount: 2, numericCount: 2, sum: '9007199254740992.999999999999' },
  ]);
});

test('counts every row and keeps an empty group separate from ungrouped rows', () => {
  assert.deepEqual(aggregate([{ group: null, value: '1' }, { group: '', value: '' }], 'COUNT'), [
    { group: null, rowCount: 1, numericCount: 0, sum: '0' },
    { group: '', rowCount: 1, numericCount: 0, sum: '0' },
  ]);
});
