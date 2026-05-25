import asyncio
import logging
from tests.test_why_engine import test_why_service_and_linter
from tests.test_agents import test_agents
from tests.test_cep_compiler import test_cep_compiler
from tests.test_ops_diagnoser import test_ops_diagnoser
from tests.test_monthly_reviewer import test_monthly_reviewer

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("run_all")

async def main():
    logger.info("Starting local verification of Python Cognition Engine...")
    
    logger.info("Running: test_why_service_and_linter")
    await test_why_service_and_linter()
    logger.info("SUCCESS: test_why_service_and_linter")
    
    logger.info("Running: test_agents")
    await test_agents()
    logger.info("SUCCESS: test_agents")
    
    logger.info("Running: test_cep_compiler")
    await test_cep_compiler()
    logger.info("SUCCESS: test_cep_compiler")
    
    logger.info("Running: test_ops_diagnoser")
    await test_ops_diagnoser()
    logger.info("SUCCESS: test_ops_diagnoser")
    
    logger.info("Running: test_monthly_reviewer")
    await test_monthly_reviewer()
    logger.info("SUCCESS: test_monthly_reviewer")
    
    logger.info("All 5 tests completed successfully and verified locally!")

if __name__ == "__main__":
    asyncio.run(main())
