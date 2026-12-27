package tests;

import com.seibel.distanthorizons.api.enums.config.EDhApiDataCompressionMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.core.dataObjects.fullData.FullDataPointIdMap;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.file.fullDatafile.V2.StonePillarUpdate;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.sql.dto.FullDataSourceV2DTO;
import com.seibel.distanthorizons.core.sql.repo.FullDataSourceV2Repo;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.WorldGenUtil;
import com.seibel.distanthorizons.core.util.objects.dataStreams.DhDataOutputStream;
import com.seibel.distanthorizons.core.util.threading.PositionalLockProvider;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

/** Saved eroded badlands have to be generated again exactly once, without touching anything that came from real chunks. */
public class StonePillarUpdateTest
{
	private static final int COLUMN_COUNT = FullDataSourceV2.WIDTH * FullDataSourceV2.WIDTH;
	private static final byte GENERATED = EDhApiWorldGenerationStep.FEATURES.value;
	private static final byte EXPLORED = EDhApiWorldGenerationStep.LIGHT.value;
	private static final byte ROUGH = WorldGenUtil.SEED_ROUGH_STEP.value;
	
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();
	
	
	
	@Test
	public void onlyGeneratedBadlandsAreUpdated() throws Exception
	{
		long mixedPos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, -3, 5);
		long exploredPos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, -4, 5);
		long desertPos = DhSectionPos.encode(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL, 7, 5);
		long lowDetailPos = DhSectionPos.encode((byte) (DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + 1), -2, 2);
		
		File file = new File(this.folder.getRoot(), "test.sqlite");
		try (FullDataSourceV2Repo repo = new FullDataSourceV2Repo("jdbc:sqlite", file))
		{
			save(repo, mixedPos, EDhApiDataCompressionMode.Z_STD_BLOCK, GENERATED, EXPLORED, "minecraft:desert", "minecraft:eroded_badlands");
			save(repo, exploredPos, EDhApiDataCompressionMode.LZMA2, EXPLORED, EXPLORED, "minecraft:eroded_badlands");
			save(repo, desertPos, EDhApiDataCompressionMode.LZMA2, GENERATED, GENERATED, "minecraft:desert", "minecraft:badlands");
			save(repo, lowDetailPos, EDhApiDataCompressionMode.LZMA2, GENERATED, GENERATED, "minecraft:eroded_badlands");
			Assert.assertEquals(0, repo.getChildPositionsToRegen(0, 0, -1, 100).size());
			
			Assert.assertEquals(1, StonePillarUpdate.run(repo, new PositionalLockProvider()));
			
			LongArrayList regenPosList = repo.getChildPositionsToRegen(0, 0, -1, 100);
			Assert.assertEquals(1, regenPosList.size());
			Assert.assertEquals(mixedPos, regenPosList.getLong(0));
			assertSteps(repo, mixedPos, ROUGH, EXPLORED);
			assertSteps(repo, exploredPos, EXPLORED, EXPLORED);
			assertSteps(repo, desertPos, GENERATED, GENERATED);
			assertSteps(repo, lowDetailPos, GENERATED, GENERATED);
			
			// terrain that was generated afterwards is correct
			save(repo, mixedPos, EDhApiDataCompressionMode.LZMA2, GENERATED, EXPLORED, "minecraft:eroded_badlands");
			Assert.assertEquals(0, StonePillarUpdate.run(repo, new PositionalLockProvider()));
			assertSteps(repo, mixedPos, GENERATED, EXPLORED);
		}
		
		// it's also remembered after a restart
		try (FullDataSourceV2Repo repo = new FullDataSourceV2Repo("jdbc:sqlite", file))
		{
			Assert.assertEquals(0, StonePillarUpdate.run(repo, new PositionalLockProvider()));
			assertSteps(repo, mixedPos, GENERATED, EXPLORED);
		}
	}
	
	@Test
	public void closedDatabaseIsIgnored() throws Exception
	{
		FullDataSourceV2Repo repo = new FullDataSourceV2Repo("jdbc:sqlite", new File(this.folder.getRoot(), "closed.sqlite"));
		repo.close();
		Assert.assertEquals(0, StonePillarUpdate.run(repo, new PositionalLockProvider()));
	}
	
	
	
	//=========//
	// helpers //
	//=========//
	
	/** the first half of the columns has the first step, the other half the second one */
	private static void save(FullDataSourceV2Repo repo, long pos, EDhApiDataCompressionMode compressionMode, byte firstStep, byte secondStep, String... biomeNames) throws Exception
	{
		LongArrayList[] columns = new LongArrayList[COLUMN_COUNT];
		byte[] steps = new byte[COLUMN_COUNT];
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			columns[i] = new LongArrayList(new long[] { FullDataPointUtil.encode(0, 10, 0, (byte) 0, (byte) 15) });
			steps[i] = (i < COLUMN_COUNT / 2) ? firstStep : secondStep;
		}
		
		try (FullDataSourceV2 dataSource = FullDataSourceV2.createWithData(pos, new FullDataPointIdMap(pos), columns, steps, new byte[COLUMN_COUNT]);
			FullDataSourceV2DTO dto = FullDataSourceV2DTO.CreateFromDataSource(dataSource, compressionMode))
		{
			// blocks and biomes can't be created without the game
			ByteArrayList mapping = new ByteArrayList();
			try (DhDataOutputStream out = DhDataOutputStream.create(compressionMode, mapping))
			{
				out.writeInt(biomeNames.length);
				for (String biomeName : biomeNames)
				{
					out.writeUTF(biomeName + "_DH-BSW_minecraft:stone_STATE_");
				}
			}
			dto.compressedMappingByteArray.clear();
			dto.compressedMappingByteArray.addAll(mapping);
			repo.save(dto);
		}
	}
	
	private static void assertSteps(FullDataSourceV2Repo repo, long pos, byte firstStep, byte secondStep)
	{
		ByteArrayList steps = new ByteArrayList();
		repo.getColumnGenerationStepForPos(pos, steps);
		Assert.assertEquals(COLUMN_COUNT, steps.size());
		for (int i = 0; i < COLUMN_COUNT; i++)
		{
			Assert.assertEquals("column " + i, (i < COLUMN_COUNT / 2) ? firstStep : secondStep, steps.getByte(i));
		}
	}
	
}
