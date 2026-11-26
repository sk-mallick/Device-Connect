const { runAllTests } = require('./server.test');

runAllTests()
  .then(() => {
    process.exit(0);
  })
  .catch((err) => {
    console.error('\nTest suite failed:', err);
    process.exit(1);
  });
