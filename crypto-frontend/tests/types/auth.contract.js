// @ts-check

/** @type {import('../../src/contracts/auth').RegisterAccountInput} */
const registration = {
  username: 'alice',
  password: 'secret',
  email: undefined,
  displayName: undefined
}

/** @type {import('../../src/contracts/auth').AuthenticationData} */
const authentication = {
  accessToken: 'token',
  user: {
    userId: 1,
    username: registration.username,
    displayName: null,
    roles: ['ROLE_USER']
  },
  demo: false
}

void authentication
