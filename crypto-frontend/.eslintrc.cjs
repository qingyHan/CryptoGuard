module.exports = {
  root: true,
  ignorePatterns: [
    "dist/",
    "node_modules/",
    "coverage/",
    "playwright-report/",
    "test-results/",
  ],
  env: {
    browser: true,
    es2022: true,
    node: true,
  },
  extends: [
    "eslint:recommended",
    "plugin:vue/vue3-recommended",
    "@vue/eslint-config-prettier",
  ],
  parserOptions: {
    ecmaVersion: "latest",
    sourceType: "module",
  },
  rules: {
    "no-unused-vars": ["warn", { argsIgnorePattern: "^_" }],
    "vue/no-mutating-props": ["error", { shallowOnly: true }],
    "vue/attributes-order": "off",
    "vue/multi-word-component-names": "off",
    "vue/no-v-html": "off",
    "prettier/prettier": "off",
  },
};
