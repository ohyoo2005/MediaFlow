// The pages are plain scripts: unused and undefined names are what a build would otherwise catch.
import globals from 'globals';

export default [
  {
    files: ['**/*.js'],
    languageOptions: { sourceType: 'script', globals: { ...globals.browser, Hls: 'readonly', qrcode: 'readonly' } },
    rules: { 'no-undef': 'error', 'no-unused-vars': ['error', { caughtErrors: 'none' }] },
  },
];
