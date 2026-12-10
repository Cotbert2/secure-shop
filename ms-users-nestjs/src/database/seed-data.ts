/*
 * ============================================================
 * ROLES
 * ============================================================
 */

export const rolesSeed = [
  'ADMIN',
  'CLIENTE',
  'OPERADOR',
] as const;

/*
 * ============================================================
 * USUARIOS
 * ============================================================
 */

export const usersSeed = [

  {
    cedula: '1712345675',
    nombres: 'Juan Carlos',
    apellidos: 'Pérez López',
    fechaNacimiento: '1990-05-15',
    username: 'jperez',
    email: 'jperez@example.com',
    telefono: '0991000001',
    password: 'ClaveSegura2026!',
    estado: true,

    roles: [
      'ADMIN',
    ],
  },

  {
    cedula: '1723456784',
    nombres: 'María Fernanda',
    apellidos: 'Gómez Ruiz',
    fechaNacimiento: '1992-08-20',
    username: 'mgomez',
    email: 'mgomez@example.com',
    telefono: '0991000002',
    password: 'ClaveSegura2026!',
    estado: true,

    roles: [
      'CLIENTE',
    ],
  },

  {
    cedula: '0503495350',
    nombres: 'Carlos Andrés',
    apellidos: 'Vega Torres',
    fechaNacimiento: '1988-11-10',
    username: 'cvega',
    email: 'cvega@example.com',
    telefono: '0991000003',
    password: 'ClaveSegura2026!',
    estado: true,

    roles: [
      'CLIENTE',
    ],
  },

  {
    cedula: '1102345673',
    nombres: 'Ana Lucía',
    apellidos: 'Mendoza Silva',
    fechaNacimiento: '1995-03-25',
    username: 'amendoza',
    email: 'amendoza@example.com',
    telefono: '0991000004',
    password: 'ClaveSegura2026!',
    estado: true,

    roles: [
      'OPERADOR',
    ],
  },

  {
    cedula: '0912345675',
    nombres: 'Luis Alberto',
    apellidos: 'Castro Molina',
    fechaNacimiento: '1998-07-12',
    username: 'lcastro',
    email: 'lcastro@example.com',
    telefono: '0991000005',
    password: 'ClaveSegura2026!',
    estado: true,

    roles: [
      'CLIENTE',
    ],
  },

] as const;
